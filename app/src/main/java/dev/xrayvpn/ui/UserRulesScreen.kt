package dev.xrayvpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.xrayvpn.HomeModel
import dev.xrayvpn.profiles.DomainRuleTransfer
import dev.xrayvpn.profiles.UserRouteAction
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import kotlinx.coroutines.delay

/**
 * Small, well-known ad/tracking hosts used by the "Реклама и трекеры" preset.
 * The bundled GeoData contains only category-ru, so this preset must not pretend to be a
 * full ad-block list: it adds exactly these domains (with subdomains) and says so in the UI.
 */
private val adTrackerHosts = listOf(
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "googletagmanager.com",
    "google-analytics.com",
    "app-measurement.com",
    "adservice.google.com",
    "scorecardresearch.com",
)

/**
 * Domain-only quick presets for services that Russian operators often keep reachable in their
 * official white lists. They are static suffix rules (subdomains included): no IP subnets and no
 * runtime lookups. Availability still depends on the operator, so the UI never promises access.
 */
private data class DomainPreset(
    val label: String,
    val title: String,
    val hosts: List<String>,
)

private val vkPreset = DomainPreset(
    label = "+ ВК",
    title = "ВК",
    hosts = listOf(
        "vk.com",
        "vk.ru",
        "vkvideo.ru",
        "userapi.com",
        "vk-cdn.net",
        "vkuservideo.net",
        "vk.me",
        "mycdn.me",
    ),
)

private val yandexPreset = DomainPreset(
    label = "+ Яндекс",
    title = "Яндекс",
    hosts = listOf(
        "yandex.ru",
        "ya.ru",
        "yandex.net",
        "yandex.com",
        "yastatic.net",
        "yandexcloud.net",
        "dzen.ru",
        "mail.ru",
    ),
)

private val gosuslugiPreset = DomainPreset(
    label = "+ Госуслуги",
    title = "Госуслуги",
    hosts = listOf(
        "gosuslugi.ru",
        "gov.ru",
        "mos.ru",
        "nalog.gov.ru",
        "nalog.ru",
        "pfr.gov.ru",
        "fssp.gov.ru",
        "mintrud.gov.ru",
    ),
)

private val banksPreset = DomainPreset(
    label = "+ Банки и маркетплейсы",
    title = "Банки и маркетплейсы",
    hosts = listOf(
        "sberbank.ru",
        "sber.ru",
        "tinkoff.ru",
        "tbank.ru",
        "alfa.ru",
        "vtb.ru",
        "ozon.ru",
        "wildberries.ru",
        "avito.ru",
        "market.yandex.ru",
    ),
)

private val directPresets = listOf(vkPreset, yandexPreset, gosuslugiPreset, banksPreset)

@Composable
internal fun UserRulesScreen(model: HomeModel) {
    var quick by rememberSaveable { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var dialogOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    val importControl = rememberListImport(
        parse = DomainRuleTransfer::parse,
        apply = { rules ->
            model.saveUserRules(DomainRuleTransfer.merge(model.userRules, rules))
            "Импортировано правил: ${rules.size}."
        },
    )
    val editing = editingId?.let { id -> model.userRules.firstOrNull { it.id == id } }
    val candidate = remember(quick) { quickRule(quick) }
    val duplicate = candidate != null && model.userRules.any {
        it.kind == candidate.kind && it.value == candidate.value
    }
    val categoryRuAdded = model.userRules.any {
        it.kind == UserRouteKind.GEOSITE && it.value == UserRouteRule.CATEGORY_RU
    }
    val pendingAds = remember(model.userRules) {
        val existingHosts = existingDomainValues(model.userRules)
        adTrackerHosts.count { it !in existingHosts }
    }
    val pendingDirectPresets = remember(model.userRules) {
        val existingHosts = existingDomainValues(model.userRules)
        directPresets.associateWith { preset ->
            preset.hosts.distinct().count { it !in existingHosts }
        }
    }
    val pendingWhiteList = remember(model.userRules) {
        val existingHosts = existingDomainValues(model.userRules)
        directPresets.flatMap { it.hosts }.distinct().count { it !in existingHosts }
    }

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(5_000)
            notice = null
        }
    }

    fun openAdd() {
        editingId = null
        dialogOpen = true
    }

    fun openEdit(rule: UserRouteRule) {
        editingId = rule.id
        dialogOpen = true
    }

    fun addQuick(action: UserRouteAction) {
        val rule = candidate?.copy(action = action) ?: return
        if (model.userRules.any { it.kind == rule.kind && it.value == rule.value }) {
            notice = "Такое правило уже есть."
            return
        }
        model.saveUserRules(model.userRules + rule)
        quick = ""
        notice = "Добавлено: ${rule.value} → ${action.shortLabel()}"
    }

    fun addCategoryRu() {
        if (categoryRuAdded) return
        val rule = UserRouteRule(
            kind = UserRouteKind.GEOSITE,
            value = UserRouteRule.CATEGORY_RU,
            action = UserRouteAction.DIRECT,
            includeSubdomains = false,
        )
        model.saveUserRules(model.userRules + rule)
        notice = "Добавлен встроенный список РФ-доменов → напрямую."
    }

    fun addAdTrackerBlock() {
        val existingHosts = model.userRules
            .filter { it.kind == UserRouteKind.DOMAIN }
            .mapTo(mutableSetOf()) { it.value }
        val additions = adTrackerHosts.mapNotNull { host ->
            UserRouteRule.normalize(UserRouteKind.DOMAIN, host, includeSubdomains = true)
                ?.copy(action = UserRouteAction.BLOCK)
        }.filter { existingHosts.add(it.value) }
        if (additions.isEmpty()) {
            notice = "Правила для этих рекламных доменов уже добавлены."
            return
        }
        model.saveUserRules(model.userRules + additions)
        notice = "Добавлено правил: ${additions.size}. Это базовый список, не полный фильтр."
    }

    fun addDirectHosts(hosts: List<String>): Int {
        val existingHosts = existingDomainValues(model.userRules).toMutableSet()
        val additions = hosts.mapNotNull { host ->
            UserRouteRule.normalize(UserRouteKind.DOMAIN, host, includeSubdomains = true)
                ?.copy(action = UserRouteAction.DIRECT)
        }.filter { existingHosts.add(it.value) }
        if (additions.isNotEmpty()) model.saveUserRules(model.userRules + additions)
        return additions.size
    }

    fun addDirectPreset(preset: DomainPreset) {
        val added = addDirectHosts(preset.hosts)
        notice = if (added == 0) {
            "Домены списка «${preset.title}» уже добавлены."
        } else {
            "Добавлено правил: $added → напрямую."
        }
    }

    fun addWhiteList() {
        val added = addDirectHosts(directPresets.flatMap { it.hosts })
        notice = if (added == 0) {
            "Все домены белого списка уже добавлены."
        } else {
            "Добавлено правил: $added → напрямую (ВК, Яндекс, Госуслуги, Банки)."
        }
    }

    LazyColumn(
        Modifier.widthIn(max = 760.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("quick") {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionLabel("БЫСТРОЕ ДОБАВЛЕНИЕ")
                    RulesTextField(
                        value = quick,
                        onValueChange = { quick = it.take(253) },
                        placeholder = "example.com или 192.168.1.0/24",
                        isError = quick.isNotBlank() && candidate == null,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        UserRouteAction.entries.forEach { action ->
                            ActionButton(
                                label = action.shortLabel(),
                                action = action,
                                enabled = candidate != null && !duplicate,
                                onClick = { addQuick(action) },
                            )
                        }
                    }
                    Text(
                        when {
                            quick.isBlank() -> "Домены добавляются вместе с поддоменами. IP и подсети — как есть."
                            candidate == null -> "Проверь формат домена или IP-адреса."
                            duplicate -> "Такое правило уже есть в списке."
                            else -> "Будет добавлено: ${describe(candidate)}."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            quick.isNotBlank() && candidate == null -> MaterialTheme.colorScheme.error
                            duplicate -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }

        item("presets") {
            val directAccent = successColor(MaterialTheme.colorScheme.surface.luminance() < 0.5f)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel("ГОТОВЫЕ СПИСКИ", Modifier.padding(start = 4.dp, top = 4.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PresetChip(
                        label = "+ РФ напрямую",
                        added = categoryRuAdded,
                        onClick = { addCategoryRu() },
                    )
                    PresetChip(
                        label = "+ Блок рекламы",
                        added = pendingAds == 0,
                        onClick = { addAdTrackerBlock() },
                    )
                    directPresets.forEach { preset ->
                        PresetChip(
                            label = preset.label,
                            added = pendingDirectPresets[preset] == 0,
                            accent = directAccent,
                            onClick = { addDirectPreset(preset) },
                        )
                    }
                    PresetChip(
                        label = "+ Белый список",
                        added = pendingWhiteList == 0,
                        accent = directAccent,
                        onClick = { addWhiteList() },
                    )
                    PresetChip(
                        label = "Точная настройка",
                        added = false,
                        onClick = { openAdd() },
                    )
                }
                Text(
                    "Готовые списки добавляют только домены — вместе с поддоменами, без IP-подсетей. " +
                        "Доступность зависит от оператора и региона и не гарантируется.",
                    Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val message = notice
        if (message != null) {
            item("notice") {
                Surface(
                    color = MaterialTheme.colorScheme.onSurface,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text(
                        message,
                        Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.surface,
                    )
                }
            }
        }

        item("rules-title") {
            Column(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("ПРАВИЛА", Modifier.weight(1f))
                    Text(
                        model.userRules.size.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "Проверяются сверху вниз: первое совпадение важнее. «Напрямую» идёт мимо VPN, «Блок» отбрасывает трафик. " +
                        "Изменения применятся после переподключения.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item("domain-transfer") {
            ListTransferActions(importControl) { exportOpen = true }
        }

        if (model.userRules.isEmpty()) {
            item("empty") {
                Text(
                    "Пока пусто. Добавь домен или IP выше — правило сохранится сразу.",
                    Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        items(model.userRules, key = { it.id }) { rule ->
            RuleRow(
                rule = rule,
                onEdit = { openEdit(rule) },
                onDelete = { model.saveUserRules(model.userRules.filterNot { it.id == rule.id }) },
            )
        }

        item("bottom") { Spacer(Modifier.heightIn(min = 2.dp)) }
    }

    if (dialogOpen) {
        RuleDialog(model = model, initial = editing) {
            dialogOpen = false
            editingId = null
        }
    }
    if (exportOpen) {
        val domains = model.userRules.filter(DomainRuleTransfer::supports)
        ListExportSheet(
            title = "Экспорт доменов",
            document = domains.takeIf { it.isNotEmpty() }?.let {
                ExportDocument("Hray-domains.json", "application/json") { DomainRuleTransfer.export(it) }
            },
            onDismiss = { exportOpen = false },
        ) {
            TransferStatus(
                if (domains.isEmpty()) "Нет доменных правил для экспорта."
                else "JSON включает домены, готовые списки и их действия. Правила для IP-адресов не включаются.",
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.48.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RulesTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isError: Boolean,
) {
    val shape = RoundedCornerShape(14.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
                    .then(
                        if (isError) {
                            Modifier.border(1.5.dp, MaterialTheme.colorScheme.error, shape)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                inner()
            }
        },
    )
}

@Composable
private fun RowScope.ActionButton(
    label: String,
    action: UserRouteAction,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val background = when (action) {
        UserRouteAction.PROXY -> MaterialTheme.colorScheme.primary
        UserRouteAction.DIRECT -> successColor(dark)
        UserRouteAction.BLOCK -> dangerColor(dark)
    }
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 38.dp)
            .clip(CircleShape)
            .background(background.copy(alpha = if (enabled) 1f else 0.38f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 6.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            color = if (action == UserRouteAction.PROXY) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                Color.White
            },
        )
    }
}

@Composable
private fun PresetChip(
    label: String,
    added: Boolean,
    onClick: () -> Unit,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(
                if (added) accent.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                enabled = !added,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (added) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun RuleRow(
    rule: UserRouteRule,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val dismissState = rememberSwipeToDismissBoxState()
    val shape = RoundedCornerShape(18.dp)
    val swiping = dismissState.dismissDirection != SwipeToDismissBoxValue.Settled
    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        if (swiping) MaterialTheme.colorScheme.errorContainer else Color.Transparent,
                        shape,
                    )
                    .padding(horizontal = 22.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (swiping) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            "Удалить",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        },
        enableDismissFromStartToEnd = false,
        onDismiss = { direction ->
            if (direction == SwipeToDismissBoxValue.EndToStart) onDelete()
        },
    ) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = shape, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(),
                        onClickLabel = "Изменить правило",
                        role = Role.Button,
                        onClick = onEdit,
                    )
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        ruleTitle(rule),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        ruleSubtitle(rule),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                RuleBadge(rule.action)
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDelete),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Удалить правило ${ruleTitle(rule)}",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleBadge(action: UserRouteAction) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val accent = when (action) {
        UserRouteAction.PROXY -> warningColor(dark)
        UserRouteAction.DIRECT -> successColor(dark)
        UserRouteAction.BLOCK -> dangerColor(dark)
    }
    Box(
        Modifier
            .background(accent.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            action.shortLabel(),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun RuleDialog(model: HomeModel, initial: UserRouteRule?, close: () -> Unit) {
    val preset = initial?.kind == UserRouteKind.GEOSITE
    var kind by remember(initial?.id) { mutableStateOf(initial?.kind ?: UserRouteKind.DOMAIN) }
    var action by remember(initial?.id) { mutableStateOf(initial?.action ?: UserRouteAction.PROXY) }
    var value by remember(initial?.id) { mutableStateOf(initial?.value.orEmpty()) }
    var subdomains by remember(initial?.id) { mutableStateOf(initial?.includeSubdomains ?: true) }
    val normalized = UserRouteRule.normalize(kind, value, subdomains)?.copy(action = action)
    val duplicate = normalized != null && model.userRules.any {
        it.id != initial?.id && it.kind == normalized.kind && it.value == normalized.value
    }
    val hint = when {
        value.isBlank() -> null
        normalized == null -> "Проверь формат адреса"
        duplicate -> "Такое правило уже есть"
        else -> null
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (initial == null) "Новое правило" else "Изменить правило") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (if (preset) listOf(UserRouteKind.GEOSITE) else listOf(UserRouteKind.DOMAIN, UserRouteKind.IP))
                        .forEach { item ->
                            FilterChip(
                                selected = kind == item,
                                onClick = { if (!preset) kind = item },
                                enabled = !preset,
                                label = { Text(item.label) },
                            )
                        }
                }
                if (preset) {
                    Text(
                        "Встроенный список category-ru. Можно изменить только действие.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    OutlinedField(
                        value = value,
                        onValueChange = { value = it.take(253) },
                        label = if (kind == UserRouteKind.DOMAIN) "example.com" else "1.2.3.4 или 2001:db8::/32",
                        isError = hint != null,
                    )
                    if (kind == UserRouteKind.DOMAIN) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = subdomains, onCheckedChange = { subdomains = it })
                            Text("Включая поддомены", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UserRouteAction.entries.forEach { item ->
                        FilterChip(
                            selected = action == item,
                            onClick = { action = item },
                            label = { Text(item.shortLabel()) },
                        )
                    }
                }
                if (hint != null) {
                    Text(hint, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } },
        confirmButton = {
            TextButton(
                enabled = normalized != null && !duplicate,
                onClick = {
                    val rule = normalized ?: return@TextButton
                    if (initial == null) {
                        model.saveUserRules(model.userRules + rule)
                    } else {
                        model.saveUserRules(
                            model.userRules.map { current ->
                                if (current.id == initial.id) rule.copy(id = initial.id) else current
                            },
                        )
                    }
                    close()
                },
            ) { Text(if (initial == null) "Добавить" else "Сохранить") }
        },
    )
}

@Composable
private fun OutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isError: Boolean,
) {
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun existingDomainValues(rules: List<UserRouteRule>): Set<String> =
    rules.filter { it.kind == UserRouteKind.DOMAIN }.mapTo(mutableSetOf()) { it.value }

private fun quickRule(raw: String): UserRouteRule? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val host = text.substringBefore('/')
    val addressLike = ':' in text || (host.isNotEmpty() && host.all { it.isDigit() || it == '.' })
    return if (addressLike) {
        UserRouteRule.normalize(UserRouteKind.IP, text, includeSubdomains = false)
    } else {
        UserRouteRule.normalize(UserRouteKind.DOMAIN, text, includeSubdomains = true)
    }
}

private fun describe(rule: UserRouteRule): String = when (rule.kind) {
    UserRouteKind.DOMAIN ->
        if (rule.includeSubdomains) "${rule.value} с поддоменами" else "${rule.value} только этот домен"
    UserRouteKind.IP ->
        if ('/' in rule.value) "IP-подсеть ${rule.value}" else "IP-адрес ${rule.value}"
    UserRouteKind.GEOSITE -> "встроенный список ${rule.value}"
}

private fun ruleTitle(rule: UserRouteRule): String = when (rule.kind) {
    UserRouteKind.GEOSITE -> "Российские сайты (category-ru)"
    else -> rule.value
}

private fun ruleSubtitle(rule: UserRouteRule): String = when (rule.kind) {
    UserRouteKind.GEOSITE -> "Встроенный список доменов · без IP-подсетей"
    UserRouteKind.IP -> if ('/' in rule.value) "IP-подсеть" else "IP-адрес"
    UserRouteKind.DOMAIN ->
        if (rule.includeSubdomains) "Домен · включая поддомены" else "Домен · только этот адрес"
}

private fun UserRouteAction.shortLabel(): String = when (this) {
    UserRouteAction.PROXY -> "Прокси"
    UserRouteAction.DIRECT -> "Напрямую"
    UserRouteAction.BLOCK -> "Блок"
}

private fun successColor(dark: Boolean): Color = if (dark) Color(0xFF22C55E) else Color(0xFF16A34A)

private fun dangerColor(dark: Boolean): Color = if (dark) Color(0xFFEF4444) else Color(0xFFDC2626)

private fun warningColor(dark: Boolean): Color = if (dark) Color(0xFFF59E0B) else Color(0xFFD97706)
