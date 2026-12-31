#!/usr/bin/env python3
# Structural audit for TIARCA locale resources.
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/res"
LOCALES = ["it", "de", "es", "fi", "fr", "pl", "pt-rBR", "ro"]

PLACEHOLDER_RE = re.compile(r'%(?:([1-9]\d*)\$)?([sdb])')


def parse_file(path):
    if not path.exists():
        return {}, []
    tree = ET.parse(path)
    root = tree.getroot()
    items = {}
    duplicates = []
    for child in root:
        name = child.attrib.get("name")
        if not name or child.tag not in {"string", "plurals", "string-array"}:
            continue
        key = (child.tag, name)
        if key in items:
            duplicates.append(key)
        items[key] = child
    return items, duplicates


def text_of(elem):
    if elem.tag == "string":
        return "".join(elem.itertext())
    if elem.tag == "plurals":
        return {x.attrib.get("quantity"): "".join(x.itertext()) for x in elem.findall("item")}
    if elem.tag == "string-array":
        return ["".join(x.itertext()) for x in elem.findall("item")]
    return ""


def placeholders(text):
    return [(m.group(1) or "", m.group(2)) for m in PLACEHOLDER_RE.finditer(text)]


RESOURCE_REF_RE = re.compile(r"@[A-Za-z0-9_]+/[A-Za-z0-9_.]+")


def compare_value(base, locale):
    if base.strip() and not locale.strip():
        return "empty_translation"
    if RESOURCE_REF_RE.findall(base) != RESOURCE_REF_RE.findall(locale):
        return "resource_references"
    bp, lp = placeholders(base), placeholders(locale)
    return None if bp == lp else (bp, lp)


def compare_placeholders(base_elem, locale_elem):
    if base_elem.tag == "string":
        return compare_value(text_of(base_elem), text_of(locale_elem))

    if base_elem.tag == "string-array":
        bvals = text_of(base_elem)
        lvals = text_of(locale_elem)
        if len(bvals) != len(lvals):
            return ("array_length", len(bvals), len(lvals))
        bad = []
        for i, (b, l) in enumerate(zip(bvals, lvals)):
            diff = compare_value(b, l)
            if diff is not None:
                bad.append((i, diff))
        return None if not bad else bad

    # Android locales may legitimately define additional plural categories
    # (for example Polish few/many or Romanian few). Compare each locale
    # category against the same English category when present, otherwise
    # against English "other". This validates formatting without forcing
    # English plural grammar onto other languages.
    bvals = text_of(base_elem)
    lvals = text_of(locale_elem)
    bad = []
    for quantity, ltext in lvals.items():
        btext = bvals.get(quantity, bvals.get("other"))
        if btext is None:
            bad.append((quantity, "missing_base_fallback", placeholders(ltext)))
            continue
        diff = compare_value(btext, ltext)
        if diff is not None:
            bad.append((quantity, diff))
    for quantity in bvals:
        if quantity not in lvals and quantity not in {"zero", "two", "few", "many"}:
            bad.append((quantity, "missing_locale_quantity", placeholders(bvals[quantity])))
    return None if not bad else bad


def load_locale(dirname):
    combined = {}
    dups = []
    for filename in ("strings.xml", "strings_tiarca_sync.xml"):
        data, inner_dups = parse_file(ROOT / dirname / filename)
        dups.extend((filename, k) for k in inner_dups)
        for key, elem in data.items():
            if key in combined:
                dups.append(("cross-file", key))
            combined[key] = elem
    return combined, dups


def main():
    base, base_dups = load_locale("values")
    if base_dups:
        print("DEFAULT_DUPLICATES")
        for item in base_dups:
            print("  ", item)

    # The general strings closed by audit 4.5 must remain localized.
    required_general = {("string", name) for name in (
        "file_upload_insert_confirm", "file_upload_network_required", "file_upload_connection_required",
        "file_upload_auth_required", "file_upload_busy", "file_upload_token_timeout",
        "server_client_certificate_enabled", "server_client_certificate_help", "server_client_certificate_fingerprints",
        "server_client_certificate_missing_key", "server_client_certificate_protected", "server_client_certificate_portable",
        "server_client_certificate_help_title", "server_client_certificate_help_text", "server_client_certificate_help_fingerprint",
        "server_client_certificate_copy_sha512", "server_client_certificate_copy_sha1", "server_client_certificate_copy_done",
        "server_client_certificate_generate_confirm", "server_client_certificate_generate_failed", "server_client_certificate_import_mismatch",
        "server_client_certificate_tls_required", "server_client_certificate_select_first", "server_client_certificate_backup_warning",
        "message_format_preview_title", "message_format_message_layout", "message_format_event_layout",
        "message_format_nickname_style", "message_format_bold", "message_format_italic",
        "message_format_underline", "message_format_advanced", "message_format_avatars",
        "message_format_custom_avatars", "notification_in_app_private_enabled", "notification_in_app_mentions_enabled",
        "operator_composer_user_modes", "operator_composer_details", "operator_composer_unavailable",
        "operator_composer_actions", "operator_composer_remove_ban",
        "operator_composer_extban", "operator_composer_acting", "operator_composer_matching",
        "operator_composer_mask_match", "operator_composer_preview", "operator_composer_regenerate",
        "operator_composer_missing_extban", "operator_composer_modified", "operator_composer_manual",
        "operator_composer_no_extras", "operator_composer_other_acting", "operator_composer_other_matching",
        "operator_composer_others_count", "operator_composer_country", "operator_composer_unauth",
        "operator_composer_account", "operator_composer_nonick", "operator_composer_auditorium",
        "operator_composer_mute", "operator_composer_kick", "operator_composer_ban",
        "operator_composer_timed", "operator_composer_nickname", "operator_composer_ident",
        "operator_composer_host", "operator_composer_country_invalid", "lua_close_pvt_title",
        "lua_close_pvt_empty", "lua_close_pvt_select_all", "lua_close_pvt_deselect_all",
        "lua_close_pvt_selected_count", "chat_target_changing",
        "lua_close_pvt_result", "connection_event_attempt",
        "connection_event_connected", "connection_event_failed", "connection_event_lost",
        "connection_event_fallback", "connection_event_retry", "connection_event_dns",
        "connection_event_refused", "connection_event_timeout", "connection_event_unreachable",
        "connection_event_closed", "connection_event_reset", "connection_event_tls",
        "connection_event_certificate", "connection_event_certificate_rejected", "connection_event_banned",
        "connection_event_password", "connection_event_connect_failed", "connection_event_io",
        "connection_event_unknown",
    )}
    total_errors = len(base_dups)
    if not required_general <= base.keys():
        print("Audit general keys missing from default resources:", sorted(required_general - base.keys()))
        total_errors += len(required_general - base.keys())
    for locale in LOCALES:
        dirname = f"values-{locale}"
        data, dups = load_locale(dirname)
        translatable = {key for key, elem in base.items() if elem.get("translatable") != "false"}
        missing = sorted(translatable - set(data))
        extra = sorted(set(data) - translatable)
        mismatches = []

        for key in sorted(set(base) & set(data)):
            b = base[key]
            l = data[key]
            if b.tag != l.tag:
                mismatches.append((key, "type", b.tag, l.tag))
                continue
            diff = compare_placeholders(b, l)
            if diff is not None:
                mismatches.append((key, "placeholders", diff))

        print(f"\n[{locale}]")
        print(f"resources={len(data)} missing={len(missing)} extra={len(extra)} duplicates={len(dups)} placeholder_mismatches={len(mismatches)}")
        if missing:
            print("MISSING")
            for k in missing:
                print("  ", k)
        if extra:
            print("EXTRA")
            for k in extra:
                print("  ", k)
        if dups:
            print("DUPLICATES")
            for item in dups:
                print("  ", item)
        if mismatches:
            print("PLACEHOLDER_MISMATCHES")
            for item in mismatches:
                print("  ", item)

        required_missing = required_general - data.keys()
        required_empty = {key for key in required_general & data.keys() if not text_of(data[key]).strip()}
        if required_missing or required_empty:
            print("Audit general localization:", sorted(required_missing), sorted(required_empty))
        total_errors += len(required_missing) + len(required_empty)
        total_errors += len(dups) + len(mismatches) + len(missing) + len(extra)

    # Each newly completed resource group must stay complete across all
    # supported locales. Older groups are added here as they are localized.
    complete_groups = ("identity_archive.xml", "lua_eject_strings.xml", "lua_journal_export.xml",
                       "private_history.xml", "strings_private_presence.xml", "identity_browser.xml",
                       "lua_diagnostics.xml", "lua_scripts.xml",
                       "mode_descriptions.xml", "mode_registry_strings.xml",
                       "strings_monochrome_events.xml",
                       "topic_editor_strings.xml",
                       "strings_global_font.xml",
                       "strings_nick_prefixes.xml",
                       "strings_right_clock.xml",
                       "strings_tiarca012.xml",
                       "strings_tiarca020.xml",
                       "strings_tiarca015.xml",
                       "strings_server_onboarding.xml",
                       "strings_simosnap_verification.xml",
                       "strings_tiarca_0912.xml",
                       "strings_backup.xml",
                       "strings_chat_background.xml",
                       "strings_group_a.xml",
                       "strings_group_b.xml",
                       "strings_guide.xml",
                       "strings_onboarding.xml", "strings_nickname_swipe.xml",
                       "strings_tiarca_026.xml")
    for filename in complete_groups:
        source, duplicates = parse_file(ROOT / "values" / filename)
        if not source or duplicates:
            print(f"{filename}: missing or duplicate source resources")
            total_errors += 1
            continue
        # Resource values shared by every locale are deliberately not localized.
        source = {key: elem for key, elem in source.items()
                  if elem.get("translatable") != "false"}
        for locale in LOCALES:
            target, duplicates = parse_file(ROOT / f"values-{locale}" / filename)
            missing = set(source) - set(target)
            extra = set(target) - set(source)
            mismatches = [key for key in source.keys() & target.keys()
                          if compare_placeholders(source[key], target[key]) is not None
                          or (text_of(source[key]) and not text_of(target[key]))]
            if missing or extra or duplicates or mismatches:
                print(f"{filename} {locale}: missing={sorted(missing)} extra={sorted(extra)} "
                      f"duplicates={duplicates} mismatches={sorted(mismatches)}")
                total_errors += len(missing) + len(extra) + len(duplicates) + len(mismatches)
            else:
                print(f"{filename} {locale}: {len(target)} localized resources verified")

    if total_errors:
        raise SystemExit(f"Structural translation errors: {total_errors}")


if __name__ == "__main__":
    main()
