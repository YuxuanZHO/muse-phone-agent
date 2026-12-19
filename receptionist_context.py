#!/usr/bin/env python3
"""Layered context for the receptionist (user-confirmed 2026-12-17).

Receptionist does not need Muse's full old memory. It gets:
  1. LATEST section  -- current conversation progress, injected in full.
  2. ARCHIVE-SUMMARY -- old context compressed to a short summary.
Raw history below those sections is never injected, so stale entries
cannot leak into replies or crowd out the latest progress.

STATUS-SYNC.md layout:
  <!-- RECEPTIONIST:LATEST:START --> ... <!-- RECEPTIONIST:LATEST:END -->
  <!-- RECEPTIONIST:ARCHIVE-SUMMARY:START --> ... <!-- RECEPTIONIST:ARCHIVE-SUMMARY:END -->
  ---以下为历史记录，勿当现状---   (raw history, on-demand only)

Fallbacks (markers missing): take text before the history divider;
if there is no divider either, take a character-capped head. Caps are
in characters on line boundaries, never bytes, so UTF-8 is not split
and the newest lines are not silently cut mid-sentence.
"""
import argparse
import re
import sys

LATEST_RE = re.compile(
    r"<!--\s*RECEPTIONIST:LATEST:START\s*-->(.*?)<!--\s*RECEPTIONIST:LATEST:END\s*-->",
    re.S,
)
SUMMARY_RE = re.compile(
    r"<!--\s*RECEPTIONIST:ARCHIVE-SUMMARY:START\s*-->(.*?)"
    r"<!--\s*RECEPTIONIST:ARCHIVE-SUMMARY:END\s*-->",
    re.S,
)
HISTORY_DIVIDER = "---以下为历史记录"


def cap_lines(text, max_chars):
    """Cap on a line boundary; keep the head (newest first by convention)."""
    text = text.strip()
    if max_chars <= 0 or len(text) <= max_chars:
        return text
    kept, total = [], 0
    for line in text.splitlines():
        if kept and total + len(line) + 1 > max_chars:
            break
        kept.append(line)
        total += len(line) + 1
    return "\n".join(kept).strip() + "\n（本段过长已截断，细节转 Muse。）"


def build_context(raw, latest_only=False, max_latest=6000, max_summary=1800):
    m = LATEST_RE.search(raw)
    if m:
        latest = cap_lines(m.group(1), max_latest)
    else:
        head = raw.split(HISTORY_DIVIDER, 1)[0]
        latest = cap_lines(head, max_latest)
    parts = ["【最新进展（以此为准，冲突时旧说法作废）】\n" + latest]
    if not latest_only:
        s = SUMMARY_RE.search(raw)
        if s and s.group(1).strip():
            parts.append(
                "【老上下文摘要（只作背景，需要细节时转 Muse 按需查）】\n"
                + cap_lines(s.group(1), max_summary)
            )
    return "\n\n".join(parts)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--file", required=True)
    ap.add_argument("--latest-only", action="store_true")
    ap.add_argument("--max-latest", type=int, default=6000)
    ap.add_argument("--max-summary", type=int, default=1800)
    args = ap.parse_args()
    try:
        with open(args.file, encoding="utf-8", errors="replace") as f:
            raw = f.read()
    except OSError:
        print("进度文件暂不可用，不要编造进度，涉及进度一律转 Muse。")
        return 0
    if not raw.strip():
        print("进度文件暂不可用，不要编造进度，涉及进度一律转 Muse。")
        return 0
    print(build_context(raw, args.latest_only, args.max_latest, args.max_summary))
    return 0


if __name__ == "__main__":
    sys.exit(main())
