#!/bin/sh
set -eu

# Compile only the exact network semantics supported by Candy from uBlock Origin's
# supplementary Ads list. The complete pinned source and GPL-3.0 license are shipped beside
# the generated files so recipients receive the corresponding source for this transformation.
SOURCE_REVISION="05bc031ad40c2270223f068f052970201ca1bf14"
SOURCE_ROOT="https://raw.githubusercontent.com/uBlockOrigin/uAssets/$SOURCE_REVISION"
SOURCE_URL="$SOURCE_ROOT/filters/filters.txt"
SOURCE_SHA256="c256c0be6e80a846d50609e046c56106c77476023a5a120c63f41346e5d24a79"
LICENSE_SHA256="589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2"
ADVANCED_SOURCE_NAMES="filters.txt filters-general.txt filters-mobile.txt filters-2020.txt filters-2021.txt filters-2022.txt filters-2023.txt filters-2024.txt filters-2025.txt filters-2026.txt ubo-link-shorteners.txt"
LICENSE_URL="$SOURCE_ROOT/LICENSE"
PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
ASSET_DIR="$PROJECT_DIR/app/src/main/assets"
ANDROID_TEST_ASSET_DIR="$PROJECT_DIR/app/src/androidTest/assets"
BLOCKING_ASSET_DIR="$PROJECT_DIR/app/src/blocking/assets"
TEMP_DIR=$(mktemp -d)
trap 'rm -rf "$TEMP_DIR"' EXIT HUP INT TERM

verify_sha256() {
    file_path=$1
    expected=$2
    label=$3
    actual=$(sha256sum "$file_path" | cut -d ' ' -f 1)
    if [ "$actual" != "$expected" ]; then
        echo "uAssets SHA-256 mismatch for $label: $actual" >&2
        exit 1
    fi
}

expected_source_sha256() {
    case "$1" in
        filters.txt) echo "c256c0be6e80a846d50609e046c56106c77476023a5a120c63f41346e5d24a79" ;;
        filters-general.txt) echo "9028329a1cbc0ed7a8888c7e693bf91e792f00c4e054fd3f748a8be6649911eb" ;;
        filters-mobile.txt) echo "2a1064873d494d07e327ee600bd4906d0312b9564eeb1217dd1db91709f726ff" ;;
        filters-2020.txt) echo "6f4db672c0ca29a1b21b5903e7e3a1efd94d41c1294378d2d9084e00d8e57a02" ;;
        filters-2021.txt) echo "8a0cf156efd89fc3cd64615cbbf15ec8a7d87366f74b0644504211a9d509cdc8" ;;
        filters-2022.txt) echo "e3439e802774b8b611f2c1350bdc5138f3822d2c1d9e53104cec8b442e1570f7" ;;
        filters-2023.txt) echo "9fd6b77096d52ffe91168e031322d4c1df1bfd6c9de2c78d9b77d2b52e0d319d" ;;
        filters-2024.txt) echo "04b4c7181e6dde465c184d82fd9b43d5fa3fff818c33a2544188b43f1a75dbde" ;;
        filters-2025.txt) echo "6810bd74018e6024697741321bca6b9668b24ed9afcbd9e8817a7528f14550a9" ;;
        filters-2026.txt) echo "0cb94438e931f9904799223258300d832cabad0d4d2ecc3a893aa44e666f546e" ;;
        ubo-link-shorteners.txt) echo "9fa49ec95d7e016180471628ba494e39542a0eebe46e67397402feebb361cdca" ;;
        *) return 1 ;;
    esac
}

curl --fail --location --silent --show-error --connect-timeout 15 --max-time 120 "$SOURCE_URL" > "$TEMP_DIR/source.txt"
verify_sha256 "$TEMP_DIR/source.txt" "$SOURCE_SHA256" "filters/filters.txt"
curl --fail --location --silent --show-error --connect-timeout 15 --max-time 120 "$LICENSE_URL" > "$TEMP_DIR/license.txt"
verify_sha256 "$TEMP_DIR/license.txt" "$LICENSE_SHA256" "LICENSE"

for source_name in $ADVANCED_SOURCE_NAMES; do
    curl --fail --location --silent --show-error --connect-timeout 15 --max-time 120 \
        "$SOURCE_ROOT/filters/$source_name" > "$TEMP_DIR/$source_name"
    verify_sha256 "$TEMP_DIR/$source_name" "$(expected_source_sha256 "$source_name")" "filters/$source_name"
done

EXPECTED_INCLUDES="filters-2020.txt
filters-2021.txt
filters-2022.txt
filters-2023.txt
filters-2024.txt
filters-2025.txt
filters-2026.txt
filters-general.txt
filters-mobile.txt
ubo-link-shorteners.txt"
ACTUAL_INCLUDES=$(sed -n 's/^!#include //p' "$TEMP_DIR/source.txt" | LC_ALL=C sort -u)
if [ "$ACTUAL_INCLUDES" != "$EXPECTED_INCLUDES" ]; then
    echo "Refusing uAssets update: filters.txt include manifest changed" >&2
    printf '%s\n' "$ACTUAL_INCLUDES" >&2
    exit 1
fi

for source_name in $ADVANCED_SOURCE_NAMES; do
    printf '! Candy source file: filters/%s\n' "$source_name"
    printf '! Candy source SHA-256: %s\n' \
        "$(sha256sum "$TEMP_DIR/$source_name" | cut -d ' ' -f 1)"
    cat "$TEMP_DIR/$source_name"
    printf '\n'
done > "$TEMP_DIR/uassets_advanced_filters_source.txt"

python3 "$PROJECT_DIR/scripts/compile_easylist_cosmetic.py" \
    --source-file "$TEMP_DIR/uassets_advanced_filters_source.txt" \
    --asset-kind uassets \
    --include-generics \
    --revision "$SOURCE_REVISION" \
    --output "$TEMP_DIR/uassets_cosmetic_rules.txt" \
    --min-hide-rules 8000 \
    --min-exception-rules 400 \
    --min-generic-rules 200 \
    --min-generic-hide-exceptions 1000

python3 "$PROJECT_DIR/scripts/compile_advanced_filters.py" \
    --source-file "$TEMP_DIR/uassets_advanced_filters_source.txt" \
    --revision "$SOURCE_REVISION" \
    --output "$TEMP_DIR/uassets_advanced_filters.txt" \
    --min-request-rules 250 \
    --min-popup-rules 25 \
    --min-popunder-rules 20

python3 "$PROJECT_DIR/scripts/compile_procedural_cosmetic.py" \
    --source-file "$TEMP_DIR/uassets_advanced_filters_source.txt" \
    --revision "$SOURCE_REVISION" \
    --output "$TEMP_DIR/uassets_procedural_cosmetic_rules.txt" \
    --min-rules 20

# Match Candy's deliberately small ABP/uBlock network subset:
#   ||request-host^
#   ||request-host^$domain=page-host|other-page-host[,3p]
# and their @@ allow forms. Conditional sections and every other modifier are excluded.
awk '
    BEGIN { conditional_depth = 0 }
    /^!#if/ {
        conditional_depth += 1
        next
    }
    /^!#endif/ {
        if (conditional_depth > 0) conditional_depth -= 1
        next
    }
    conditional_depth > 0 { next }
    {
        line = $0
        sub(/\r$/, "", line)
        action = "block"
        if (line ~ /^@@/) {
            action = "allow"
            sub(/^@@/, "", line)
        }
        if (line !~ /^\|\|[A-Za-z0-9.-]+\^/) next

        part_count = split(line, parts, "\\$")
        pattern = parts[1]
        if (pattern !~ /^\|\|[A-Za-z0-9.-]+\^$/) next
        request_host = pattern
        sub(/^\|\|/, "", request_host)
        sub(/\^$/, "", request_host)
        request_host = tolower(request_host)

        if (part_count == 1) {
            print action "\thost\t" request_host
            next
        }
        if (part_count > 2) next
        option_count = split(parts[2], options, ",")
        domain_option = ""
        valid = 1
        for (option_index = 1; option_index <= option_count; option_index++) {
            option = options[option_index]
            if (option ~ /^(domain|from)=/) {
                if (domain_option != "") valid = 0
                domain_option = option
                sub(/^(domain|from)=/, "", domain_option)
            } else if (option != "3p" && option != "third-party") {
                valid = 0
            }
        }
        if (!valid || domain_option == "" || domain_option ~ /[~*]/) next

        domain_count = split(domain_option, domains, "\\|")
        for (domain_index = 1; domain_index <= domain_count; domain_index++) {
            page_host = tolower(domains[domain_index])
            if (page_host ~ /^[A-Za-z0-9.-]+$/) {
                print action "\tpair\t" request_host "\t" page_host
            }
        }
    }
' "$TEMP_DIR/source.txt" | LC_ALL=C sort -u > "$TEMP_DIR/rules.txt"

awk -F '\t' '$1 == "block" && $2 == "host" { print $3 }' \
    "$TEMP_DIR/rules.txt" > "$TEMP_DIR/blocked_hosts.txt"
awk -F '\t' '$1 == "block" && $2 == "pair" { print $3 "\t" $4 }' \
    "$TEMP_DIR/rules.txt" > "$TEMP_DIR/blocked_pairs.txt"
awk -F '\t' '
    $1 == "allow" && $2 == "host" { print $3 "\t*" }
    $1 == "allow" && $2 == "pair" { print $3 "\t" $4 }
' "$TEMP_DIR/rules.txt" > "$TEMP_DIR/allowed_pairs.txt"

BLOCK_HOST_COUNT=$(wc -l < "$TEMP_DIR/blocked_hosts.txt" | tr -d ' ')
BLOCK_PAIR_COUNT=$(wc -l < "$TEMP_DIR/blocked_pairs.txt" | tr -d ' ')
ALLOW_PAIR_COUNT=$(wc -l < "$TEMP_DIR/allowed_pairs.txt" | tr -d ' ')
TOTAL_COUNT=$((BLOCK_HOST_COUNT + BLOCK_PAIR_COUNT + ALLOW_PAIR_COUNT))
if [ "$BLOCK_HOST_COUNT" -lt 35 ] || [ "$BLOCK_PAIR_COUNT" -lt 5 ] || \
    [ "$ALLOW_PAIR_COUNT" -lt 1 ] || [ "$TOTAL_COUNT" -gt 256 ]; then
    echo "Refusing uAssets update: unexpected supported rule counts " \
        "$BLOCK_HOST_COUNT/$BLOCK_PAIR_COUNT/$ALLOW_PAIR_COUNT" >&2
    exit 1
fi

write_header() {
    description=$1
    count=$2
    printf '# Generated %s. Do not edit by hand.\n' "$description"
    printf '# Source: %s\n' "$SOURCE_URL"
    printf '# Source revision: %s\n' "$SOURCE_REVISION"
    printf '%s\n' '# License: GPL-3.0; see uassets.LICENSE.txt'
    printf '# Generated rules: %s\n' "$count"
}

{
    write_header "uAssets blocked hosts" "$BLOCK_HOST_COUNT"
    cat "$TEMP_DIR/blocked_hosts.txt"
} > "$TEMP_DIR/uassets_blocked_hosts.txt"
{
    write_header "uAssets first-party-to-blocked-host pairs" "$BLOCK_PAIR_COUNT"
    printf '%s\n' '# Format: request-host<TAB>page-host'
    cat "$TEMP_DIR/blocked_pairs.txt"
} > "$TEMP_DIR/uassets_blocked_host_pairs.txt"
{
    write_header "uAssets allow exceptions" "$ALLOW_PAIR_COUNT"
    printf '%s\n' '# Format: request-host<TAB>page-host; * means every page host'
    cat "$TEMP_DIR/allowed_pairs.txt"
} > "$TEMP_DIR/uassets_allowed_host_pairs.txt"
{
    printf '%s\n' 'uBlock Origin uAssets attribution and license'
    printf '%s\n' '============================================'
    printf '%s\n' ''
    printf '%s\n' 'Vola contains modified, compiled network and cosmetic subsets from uAssets.'
    printf 'Source: %s\n' "$SOURCE_URL"
    printf 'Source revision: %s\n' "$SOURCE_REVISION"
    printf '%s\n' 'Upstream project: https://github.com/uBlockOrigin/uAssets'
    printf '%s\n' 'License: GNU General Public License version 3'
    printf '%s\n' ''
    printf '%s\n' 'Modification notice:'
    printf '%s\n' '- Exact host and positive site-to-host rules supported by Vola are compiled into plain lists.'
    printf '%s\n' '- Domain-specific and bounded generic CSS rules, #@# exceptions, and $ghide sites are compiled separately.'
    printf '%s\n' '- Bounded host-anchored URL-path/wildcard, popup, and popunder rules are compiled separately.'
    printf '%s\n' '- Literal :has-text and :remove rules use Vola-owned bounded declarative runtime.'
    printf '%s\n' '- +js(nowoif) is translated into Vola-owned window.open policy; no upstream JavaScript is shipped.'
    printf '%s\n' '- Regexes, redirects, arbitrary scriptlets, and trusted JavaScript are excluded.'
    printf '%s\n' "- The complete pinned input (uassets_filters_source.txt) and additional advanced inputs (uassets_advanced_filters_source.txt) are preserved in the GPLv3 §6 corresponding source repository at https://github.com/MikeSPL187/Browser (app/src/androidTest/assets/, pinned uAssets revision $SOURCE_REVISION)."
    printf '%s\n' '- scripts/update_uassets_filters.sh is the corresponding transformation source.'
    printf '%s\n' ''
    cat "$TEMP_DIR/license.txt"
} > "$TEMP_DIR/uassets.LICENSE.txt"

chmod 644 "$TEMP_DIR"/uassets_*.txt "$TEMP_DIR/uassets.LICENSE.txt"
mv "$TEMP_DIR/uassets_blocked_hosts.txt" "$BLOCKING_ASSET_DIR/uassets_blocked_hosts.txt"
mv "$TEMP_DIR/uassets_blocked_host_pairs.txt" "$BLOCKING_ASSET_DIR/uassets_blocked_host_pairs.txt"
mv "$TEMP_DIR/uassets_allowed_host_pairs.txt" "$BLOCKING_ASSET_DIR/uassets_allowed_host_pairs.txt"
mv "$TEMP_DIR/uassets_cosmetic_rules.txt" "$BLOCKING_ASSET_DIR/uassets_cosmetic_rules.txt"
mv "$TEMP_DIR/uassets_advanced_filters.txt" "$BLOCKING_ASSET_DIR/uassets_advanced_filters.txt"
mkdir -p "$ANDROID_TEST_ASSET_DIR"
mv "$TEMP_DIR/uassets_advanced_filters_source.txt" \
    "$ANDROID_TEST_ASSET_DIR/uassets_advanced_filters_source.txt"
mv "$TEMP_DIR/uassets_procedural_cosmetic_rules.txt" \
    "$BLOCKING_ASSET_DIR/uassets_procedural_cosmetic_rules.txt"
mv "$TEMP_DIR/uassets.LICENSE.txt" "$ASSET_DIR/uassets.LICENSE.txt"
mv "$TEMP_DIR/source.txt" "$ANDROID_TEST_ASSET_DIR/uassets_filters_source.txt"

echo "Wrote $BLOCK_HOST_COUNT hosts, $BLOCK_PAIR_COUNT block pairs, and $ALLOW_PAIR_COUNT allow pairs"
