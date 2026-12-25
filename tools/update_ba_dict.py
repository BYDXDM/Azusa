#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把蔚蓝档案全学生名录写入 mydomain.dict.yaml（幂等更新 managed 块）。

名录数据在 tools/ba_students_roster.json（154 名学生，按 EN 姓+名 去重换装，
含官中全名、官中短名、常见繁中/旧译别名、热门换装短语及多音字兼容拼写）。

依赖：pip install pypinyin
用法：
    python tools/update_ba_dict.py            # 写入/更新词典中的 BA 自动名录块
    python tools/update_ba_dict.py --check    # 只校验当前 managed 块是否最新，不写文件
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys

from pypinyin import Style, lazy_pinyin

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# 权威源在 data/rime/myvocab/；assets/shared/ 那份由 Gradle 任务 syncRimeSharedData 在构建时镜像覆盖，勿直接改
DEFAULT_DICT = os.path.join(REPO_ROOT, 'app', 'data', 'rime', 'myvocab', 'mydomain.dict.yaml')
DEFAULT_ROSTER = os.path.join(REPO_ROOT, 'tools', 'ba_students_roster.json')

BEGIN_MARK = '# === BEGIN BA 全学生名录（tools/update_ba_dict.py 自动生成，请勿手改） ==='
END_MARK = '# === END BA 全学生名录 ==='
ANCHOR_PREFIX = '#  五、联想搭配常用词'

# 不参与普通拼音词典默认读音的短语级多音字修正（音节按字对齐，稍后统一把 ü 转成 v）
PHRASE_SYLLABLE_OVERRIDES = {
    '椎名': ['zhui', 'ming'],
    '朝比奈': ['zhao', 'bi', 'nai'],
    '朝颜': ['zhao', 'yan'],
    '调月': ['diao', 'yue'],
    '角楯': ['jiao', 'dun'],
    '御伽': ['yu', 'ga'],
    '稜': ['leng'],
}

# 高权重补充的常用叫法（与块外既有词条按 (词, 编码) 去重，不覆盖既有手工权重）
CURATED_EXTRA = [
    ('桃井', 2700), ('三千留', 2650), ('凯伊', 2400), ('天童柯伊', 2550),
    ('春原雪玲', 2550), ('小旬', 2200), ('黑子', 2200), ('恐怖白子', 2450),
]

# 短名与别名黑名单：避免日常高频词被 BA 词条顶上去
SHORT_BLACKLIST = {'未来'}
ALIAS_BLACKLIST = {'未来', '希望'}

COSTUME_PREFIX_MAP = {
    '泳装': '泳装', '新年': '新年', '正月': '新年', '体操服': '体操服', '礼服': '礼服',
    '女仆': '女仆', '邦妮': '兔女郎', '武装': '武装', '偶像': '偶像', '乐队': '乐队',
    '旗袍': '旗袍', '便服': '便服', '睡衣': '睡衣', '打工': '打工', '温泉': '温泉',
    '圣诞': '圣诞', '露营': '露营', '应援团': '应援团', '导游': '导游', '骑行': '单车',
    '制服': '制服', '魔法': '魔法', '恐怖': '恐怖',
}

ASCII_SYLLABLE_RE = re.compile(r'^[a-z]+$')


def norm_syllable(s: str) -> str:
    return s.replace('ü', 'v')


def to_syllables(word: str) -> list[str]:
    """汉字词 → 不带声调、空格分隔前的音节列表（ü 统一用 v 表示）。"""
    syl = [norm_syllable(s) for s in lazy_pinyin(word, style=Style.NORMAL)]
    assert len(syl) == len(word), f'{word}: 拼音音节数({len(syl)})与字数({len(word)})不一致: {syl}'
    for phrase, fixed in PHRASE_SYLLABLE_OVERRIDES.items():
        start = 0
        while True:
            pos = word.find(phrase, start)
            if pos < 0:
                break
            for k, syll in enumerate(fixed):
                syl[pos + k] = norm_syllable(syll)
            start = pos + len(phrase)
    for s in syl:
        if not ASCII_SYLLABLE_RE.match(s):
            raise ValueError(f'{word}: 非法拼音音节 {s!r}')
    return syl


def to_code(syl: list[str]) -> str:
    return ' '.join(syl)


def extra_code_syllables(word: str, syl: list[str]) -> list[list[str]]:
    """为一个词生成次选拼音编码列表（多音字兼容，权重略低于主编码）。"""
    alts: list[list[str]] = []

    def add_with(phrase: str, char_in_phrase: str, replacements: list[str]) -> None:
        pos = word.find(phrase)
        if pos < 0:
            return
        idx = pos + phrase.index(char_in_phrase)
        for rep in replacements:
            cand = list(syl)
            cand[idx] = norm_syllable(rep)
            if cand != syl and cand not in alts:
                alts.append(cand)

    add_with('朝比奈', '朝', ['chao'])
    add_with('朝颜', '朝', ['chao'])
    add_with('调月', '调', ['tiao'])
    add_with('角楯', '楯', ['shun'])
    add_with('御伽', '伽', ['qie', 'jia'])
    if '稜' in word:
        pos = word.index('稜')
        for rep in ('ling',):
            cand = list(syl)
            cand[pos] = rep
            if cand not in alts:
                alts.append(cand)
    return alts


def is_hanzi(s: str) -> bool:
    return bool(s) and all('\u4e00' <= ch <= '\u9fff' for ch in s)


def build_section_lines(roster: list[dict]) -> tuple[list[str], set[str]]:
    """返回 (含小标题注释的词条行列表, 本块所有词的集合)。"""
    groups: dict[str, dict[tuple[str, str], int]] = {
        '官中全名': {},
        '官中短名': {},
        '繁中/旧译补充别名': {},
        '热门换装叫法': {},
        '常用补充叫法': {},
    }

    def put(group: str, word: str, syl: list[str], weight: int, with_alts: bool = False) -> None:
        word = word.strip()
        if len(word) < 2:
            return
        bucket = groups[group]
        key = (word, to_code(syl))
        if weight > bucket.get(key, 0):
            bucket[key] = weight
        if with_alts:
            for alt in extra_code_syllables(word, syl):
                akey = (word, to_code(alt))
                if weight - 60 > bucket.get(akey, 0):
                    bucket[akey] = weight - 60

    for item in roster:
        full, short = item['full'], item.get('short') or ''
        rel = bool(item.get('released_cn'))
        put('官中全名', full, to_syllables(full), 2950 if rel else 2800, with_alts=True)
        if len(short) >= 2 and is_hanzi(short) and short not in SHORT_BLACKLIST:
            put('官中短名', short, to_syllables(short), 2720 if rel else 2520, with_alts=True)
        twf = item.get('tw_full') or ''
        tws = item.get('tw_short') or ''
        if twf != full and is_hanzi(twf) and len(twf) >= 2:
            put('繁中/旧译补充别名', twf, to_syllables(twf), 2300, with_alts=True)
        if tws != short and tws not in ALIAS_BLACKLIST and len(tws) >= 2 and is_hanzi(tws):
            put('繁中/旧译补充别名', tws, to_syllables(tws), 2280, with_alts=True)
        prefixes = []
        for label in item.get('costumes') or []:
            mapped = COSTUME_PREFIX_MAP.get(label)
            if mapped and mapped not in prefixes:
                prefixes.append(mapped)
        for prefix in prefixes:
            put('热门换装叫法', prefix + short, to_syllables(prefix + short), 2350)

    for word, w in CURATED_EXTRA:
        put('常用补充叫法', word, to_syllables(word), w, with_alts=True)

    lines: list[str] = [
        BEGIN_MARK,
        '# 权重刻度沿用上方 BA 段（官中全名 2950/2800，官中短名 2720/2520，补充别名 2200~2700）。',
        '# 单字短名（如「绿」「时」「忧」）一律不收录，避免污染单字拼音输入。',
        '# 已在块外手工存在的 (词, 编码) 组合会被自动跳过，保留原权重。',
    ]
    all_words: set[str] = set()
    emitted_pairs: set[tuple[str, str]] = set()
    for group, bucket in groups.items():
        unique_bucket = [(key, w) for key, w in sorted(bucket.items(), key=lambda kv: (-kv[1], kv[0][0], kv[0][1]))
                         if not (key in emitted_pairs or emitted_pairs.add(key))]
        if not unique_bucket:
            continue
        lines.append('')
        lines.append(f'# ---- {group}（{len(unique_bucket)} 条编码） ----')
        for (word, code), weight in unique_bucket:
            lines.append(f'{word}\t{code}\t{weight}')
            all_words.add(word)
    lines.append(END_MARK)
    return lines, all_words


def extract_existing_pairs(text: str, block_start: int, block_end: int) -> set[tuple[str, str]]:
    pairs: set[tuple[str, str]] = set()
    lines = text.split('\n')
    for idx, line in enumerate(lines):
        if idx >= block_start and idx < block_end:
            continue
        s = line.strip()
        if not s or s.startswith('#'):
            continue
        parts = line.split('\t')
        if len(parts) >= 2:
            pairs.add((parts[0].strip(), parts[1].strip()))
    return pairs


def update_text(text: str, roster: list[dict]) -> str:
    lines = text.split('\n')
    begin_idx = next((i for i, l in enumerate(lines) if l.startswith('# === BEGIN BA 全学生名录')), None)
    if begin_idx is not None:
        end_idx = next((i for i in range(begin_idx, len(lines)) if lines[i].startswith('# === END BA 全学生名录')), None)
        if end_idx is None:
            raise ValueError('找到 BA 名录 BEGIN 标记但缺少 END 标记')
        block_end_exclusive = end_idx + 1
        # 去掉 BEGIN 前紧邻的空行，保持段落间距统一
        replace_start = begin_idx
        while replace_start > 0 and lines[replace_start - 1].strip() == '':
            replace_start -= 1
    else:
        anchor = next((i for i, l in enumerate(lines) if l.startswith(ANCHOR_PREFIX)), None)
        if anchor is None:
            raise ValueError(f'未找到插入锚点 {ANCHOR_PREFIX!r}')
        replace_start = anchor
        block_end_exclusive = anchor

    all_lines, _ = build_section_lines(roster)
    # 与块外既有 (词, 编码) 去重：保留块外手工权重
    outside_pairs = extract_existing_pairs(text, replace_start, block_end_exclusive)

    filtered: list[str] = []
    skipped_any = False
    for line in all_lines:
        if '\t' in line:
            w, c, _ = line.split('\t')
            if (w, c) in outside_pairs:
                skipped_any = True
                continue
        filtered.append(line)

    if skipped_any:
        # 子标题计数在去掉被块外占用的行后不再精确，改成不带计数的小标题，避免误导
        filtered = [re.sub(r'^# ---- (.+?)（\d+ 条编码） ----$', r'# ---- \1 ----', l) for l in filtered]

    prefix = list(lines[:replace_start])
    while prefix and prefix[-1].strip() == '':
        prefix.pop()
    suffix = list(lines[block_end_exclusive:])
    while suffix and suffix[0].strip() == '':
        suffix.pop(0)
    new_lines = prefix + ['', *filtered, ''] + suffix
    result = '\n'.join(new_lines)
    result = result.replace('version: "1.0.2"', 'version: "1.1.0"', 1)
    return result


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--dict', default=DEFAULT_DICT)
    ap.add_argument('--roster', default=DEFAULT_ROSTER)
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()

    with open(args.roster, encoding='utf-8') as f:
        roster_data = json.load(f)
    roster = roster_data['students']
    with open(args.dict, encoding='utf-8') as f:
        old_text = f.read()

    new_text = update_text(old_text, roster)
    if args.check:
        if new_text != old_text:
            print('BA 自动名录块不是最新，请运行 python tools/update_ba_dict.py')
            return 1
        print('BA 自动名录块为最新 ✓')
        return 0

    with open(args.dict, 'w', encoding='utf-8', newline='') as f:
        f.write(new_text)
    print(f'已写入 BA 名录（{len(roster)} 名学生）→ {args.dict}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
