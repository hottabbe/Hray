//go:build !linux

package main

import (
	"errors"
	"time"
)

var errReplayUnsupported = errors.New("shared replay journal requires Linux")

func checkReplayDir(string) error {
	return errReplayUnsupported
}

func claimReplay(string, int64, map[[32]byte]struct{}, [32]byte, time.Time) (bool, error) {
	return false, errReplayUnsupported
}
