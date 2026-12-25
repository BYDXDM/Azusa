# -*- coding: utf-8 -*-
"""update_ba_dict.py 的单元与集成测试（离线运行，不访问网络）。"""
import json
import os
import subprocess
import sys

import pytest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

import update_ba_dict as u  # noqa: E402

ROSTER_PATH = os.path.join(HERE, 'ba_students_roster.json')
DICT_PATH = os.path.join(REPO_ROOT, 'app', 'data', 'rime', 'myvocab', 'mydomain.dict.yaml')


def load_roster():
    with open(ROSTER_PATH, encoding='utf-8') as f:
        return json.load(f)['students']


def test_polyphone_and_u_umlaut_overrides():
    assert 'zhui ming chou' in u.to_code(u.to_syllables('椎名䌷'))
    assert u.to_code(u.to_syllables('伊吕波')) == 'yi lv bo'
    syl = u.to_syllables('朝比奈菲娜')
    assert u.to_code(syl) == 'zhao bi nai fei na'
    alts = [u.to_code(a) for a in u.extra_code_syllables('朝比奈菲娜', syl)]
    assert 'chao bi nai fei na' in alts

    tiao_alts = [u.to_code(a) for a in u.extra_code_syllables('调月莉音', u.to_syllables('调月莉音'))]
    assert 'tiao yue li yin' in tiao_alts

    ga_alts = [u.to_code(a) for a in u.extra_code_syllables('天神山御伽', u.to_syllables('天神山御伽'))]
    assert 'tian shen shan yu qie' in ga_alts


def test_no_single_char_entries_and_all_students_present():
    roster = load_roster()
    assert len(roster) == 154
    lines, words = u.build_section_lines(roster)
    for line in lines:
        if '\t' not in line:
            continue
        w, code, wgt = line.split('\t')
        assert len(w) >= 2, f'生成了单字词条: {line}'
        assert code and all(part.isascii() and part.isalpha() for part in code.split())
        assert int(wgt) >= 2000
    for item in roster:
        assert item['full'] in words, f"缺少学生全名: {item['full']}"


def test_idempotent_and_preserves_existing_outside_entries():
    roster = load_roster()
    base = (
        '---\nname: mydomain\nversion: "1.0.2"\nsort: by_weight\n...\n\n'
        '白子\tbai zi\t2850\n#  五、联想搭配常用词\n测试\ttest\t100\n'
    )
    once = u.update_text(base, roster)
    twice = u.update_text(once, roster)
    assert once == twice, '重复运行 update_text 必须幂等'
    assert '白子\tbai zi\t2850\n' in once
    # 块外已有 白子 bai zi，块内不应再出现相同 (词, 编码) 覆盖它
    assert once.count('白子\tbai zi\t') == 1
    assert once.count('测试\ttest\t100') == 1, '块外原有词条不得被复制'
    assert once.count('#  五、联想搭配常用词') == 1
    assert 'version: "1.1.0"' in once


def test_real_dict_contains_every_student_and_altare():
    with open(DICT_PATH, encoding='utf-8') as f:
        text = f.read()
    entries = [l.split('\t') for l in text.split('\n') if '\t' in l and not l.startswith('#')]
    full_words = {parts[0] for parts in entries}
    for item in load_roster():
        assert item['full'] in full_words, f"实际词典缺少 {item['full']}"

    altare_codes = {parts[1] for parts in entries if parts[0] == 'Altare'}
    assert 'alt' in altare_codes, '打 alt 应能命中 Altare 编码'

    env = dict(os.environ)
    env['PYTHONIOENCODING'] = 'utf-8'
    proc = subprocess.run(
        [sys.executable, os.path.join(HERE, 'check_dict.py'), DICT_PATH],
        capture_output=True, text=True, encoding='utf-8', env=env,
    )
    assert proc.returncode == 0, f'check_dict.py 未通过:\n{proc.stdout[-3000:]}\n{proc.stderr}'


if __name__ == '__main__':
    raise SystemExit(pytest.main(['-q', os.path.abspath(__file__)]))
