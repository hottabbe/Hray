package main

import (
	"bufio"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"syscall"
	"time"
)

func checkReplayDir(dir string) error {
	if !filepath.IsAbs(dir) || filepath.Clean(dir) != dir {
		return errors.New("expected a clean absolute path")
	}
	info, err := os.Lstat(dir)
	if err != nil {
		return err
	}
	if !info.IsDir() || info.Mode().Perm() != 0700 || info.Sys().(*syscall.Stat_t).Uid != uint32(os.Geteuid()) {
		return errors.New("expected a private directory owned by the service user (0700)")
	}
	return nil
}

func lockJournal(f *os.File, deadline time.Time) error {
	fd := int(f.Fd())
	for delay := time.Millisecond; ; delay = min(delay*2, 10*time.Millisecond) {
		if err := syscall.Flock(fd, syscall.LOCK_EX|syscall.LOCK_NB); err != syscall.EWOULDBLOCK {
			return err
		}
		wait := min(delay, time.Until(deadline))
		if wait <= 0 {
			return fmt.Errorf("replay lock: %w", os.ErrDeadlineExceeded)
		}
		time.Sleep(wait)
	}
}

// Each acceptance window spans exactly three consecutive buckets. Reuse a
// slot only for a later bucket, without renaming or unlinking its lock inode.
// The dispatcher mutex protects the local index; flock serializes processes.
func claimReplay(dir string, bucket int64, known map[[32]byte]struct{}, sum [32]byte, deadline time.Time) (bool, error) {
	const slots = 3
	const magic = "HrayR12\x01"
	const headerSize = len(magic) + 8
	name := filepath.Join(dir, fmt.Sprintf("route12-v1-%d", bucket%slots))
	f, err := os.OpenFile(name, os.O_CREATE|os.O_RDWR|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0600)
	if err != nil {
		return false, err
	}
	defer f.Close()
	if err := lockJournal(f, deadline); err != nil {
		return false, err
	}
	info, err := f.Stat()
	if err != nil {
		return false, err
	}
	stat := info.Sys().(*syscall.Stat_t)
	if !info.Mode().IsRegular() || info.Mode().Perm() != 0600 || stat.Nlink != 1 || stat.Uid != uint32(os.Geteuid()) {
		return false, errors.New("expected a private regular journal file (0600) without hard links")
	}

	size := info.Size()
	var header [headerSize]byte
	if size != 0 {
		if _, err := f.ReadAt(header[:], 0); err != nil {
			return false, fmt.Errorf("read replay header: %w", err)
		}
		stored := int64(binary.BigEndian.Uint64(header[len(magic):]))
		if string(header[:len(magic)]) != magic || stored < 0 || stored%slots != bucket%slots {
			return false, errors.New("invalid replay header")
		}
		if stored > bucket {
			return false, errors.New("replay journal is ahead of the clock")
		}
		if stored < bucket {
			size = 0
		}
	}
	if size == 0 {
		if len(known) != 0 {
			return false, errors.New("active replay journal disappeared")
		}
		if err := f.Truncate(0); err != nil {
			return false, err
		}
		copy(header[:], magic)
		binary.BigEndian.PutUint64(header[len(magic):], uint64(bucket))
		if _, err := f.WriteAt(header[:], 0); err != nil {
			return false, err
		}
		size = int64(headerSize)
	}

	// Each successful append adds exactly one unique digest. Read only the
	// tail written by other processes, or the whole bucket on first use.
	offset := int64(headerSize) + int64(len(known))*sha256.Size
	if size < offset || (size-offset)%sha256.Size != 0 {
		return false, errors.New("truncated replay journal")
	}
	if size > offset {
		r := bufio.NewReader(io.NewSectionReader(f, offset, size-offset))
		var digest [sha256.Size]byte
		for ; offset < size; offset += sha256.Size {
			if _, err := io.ReadFull(r, digest[:]); err != nil {
				return false, err
			}
			if _, duplicate := known[digest]; duplicate {
				return false, errors.New("duplicate replay journal entry")
			}
			known[digest] = struct{}{}
		}
	}
	if _, duplicate := known[sum]; duplicate {
		return false, nil
	}
	if _, err := f.WriteAt(sum[:], size); err != nil {
		return false, err
	}
	return true, nil
}
