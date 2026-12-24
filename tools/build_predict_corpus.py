#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从白霜大词库生成 v2 上屏联想语料 predict.txt（可复现、零外部下载依赖）。

数据源：app/src/main/assets/shared/luna_pinyin.dict.yaml（白霜词频 + 官方单字）。
输出：app/data/rime/myvocab/predict.txt（4 列：上文词 <TAB> 下一词 <TAB> 权重 <TAB> 拼音码）。

设计取舍：
- 词组切分成「左词 + 右词」，只保留左右都在词库的真实词，避开「工作→室」这类构词碎片。
- 每个词头取前 8 条并赋整数权重；带第 4 列拼音码让 librime-predict 编成 v2 库，
  用户接着打拼音时按全拼 > 打一半 > 首字母分档，无关联想自动退出不抢正常候选。
- 不写 `$` 伪词根：避免打开键盘空输入时冒出「我们/什么/可以」占位假候选。
- 日常高频口语词叠加一份人工精选搭配（CURATED），弥补纯词组切分对「明天」等词覆盖偏窄的问题。
"""

import argparse
import math
import os
import sys
from collections import Counter, defaultdict
from typing import Dict, List, Optional, Tuple

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_DICT = os.path.join(ROOT, "app/src/main/assets/shared/luna_pinyin.dict.yaml")
DEFAULT_OUT = os.path.join(ROOT, "app/data/rime/myvocab/predict.txt")

BOUND_RIGHT_SINGLE = set("室员性率式器版部组剂症业店厂校科")

# 常见日常口语上下文（顺序即优先级，权重高于自动提取搭配，保证前几位自然）。
CURATED: Dict[str, List[str]] = {
    "今天": ["晚上", "早上", "下午", "天气", "加班", "休息"],
    "明天": ["早上", "晚上", "下午", "上午", "再说"],
    "昨天": ["晚上", "昨天", "怎么", "休息"],
    "现在": ["可以", "在", "还", "已经", "准备", "去"],
    "我们": ["一起", "可以", "先", "去", "现在", "明天", "今天"],
    "你们": ["可以", "先", "现在", "在", "要"],
    "他们": ["已经", "在", "也", "可以", "现在"],
    "大家": ["好", "可以", "现在", "一起", "都"],
    "你": ["好", "可以", "在", "现在", "怎么", "先", "要"],
    "我": ["现在", "可以", "先", "想", "觉得", "知道", "刚刚"],
    "他": ["现在", "已经", "在", "可以", "也"],
    "什么": ["时候", "意思", "东西", "情况", "原因"],
    "怎么": ["了", "回事", "样", "说", "办"],
    "为什么": ["会", "要", "不", "还"],
    "可以": ["的", "吗", "了", "先", "直接", "用"],
    "谢谢": ["你", "大家", "你们", "啦"],
    "感谢": ["你", "大家", "支持"],
    "你好": ["呀", "啊", "我是", "请问"],
    "请问": ["一下", "你", "这个", "怎么"],
    "好的": ["谢谢", "我们", "那", "收到"],
    "收到": ["谢谢", "好的", "马上"],
    "吃饭": ["了吗", "去", "时间", "地点"],
    "喝水": ["了吗", "去", "时间"],
    "下班": ["了吗", "了", "时间", "一起", "后"],
    "上班": ["了吗", "时间", "路上", "了"],
    "睡觉": ["了吗", "时间", "去"],
    "起床": ["了吗", "时间", "了"],
    "工作": ["内容", "时间", "安排", "进度", "人员"],
    "时间": ["上", "到了", "安排", "节点"],
    "问题": ["吗", "了", "是", "解决", "在"],
    "事情": ["吗", "了", "这样", "处理"],
    "情况": ["吗", "怎么样", "了", "就是"],
    "地方": ["吗", "在哪", "到了"],
    "东西": ["吗", "在哪", "就是", "给"],
    "电影": ["吗", "看看", "时间", "好看"],
    "游戏": ["吗", "玩", "更新", "开始"],
    "视频": ["吗", "看看", "链接"],
    "音乐": ["吗", "听听"],
    "学习": ["吗", "资料", "计划", "时间"],
    "手机": ["吗", "没电", "充电", "重启"],
    "电脑": ["吗", "重启", "配置", "连接"],
    "网络": ["吗", "连接", "不稳定", "断了"],
    "服务器": ["吗", "重启", "配置", "部署"],
    "代码": ["吗", "提交", "修改", "编译"],
    "项目": ["吗", "进度", "上线", "需求"],
    "文件": ["吗", "下载", "发送", "打开"],
    "数据": ["吗", "同步", "备份", "分析"],
}

# 精选词的固定拼音（由词库预提取，纯函数不依赖外部文件）
CURATED_CODES = {
    '一下': 'yi xia',
    '一起': 'yi qi',
    '上': 'shang',
    '上午': 'shang wu',
    '上线': 'shang xian',
    '下午': 'xia wu',
    '下载': 'xia zai',
    '不': 'bu',
    '不稳定': 'bu wen ding',
    '东西': 'dong xi',
    '也': 'ye',
    '了': 'le',
    '了吗': 'le ma',
    '人员': 'ren yuan',
    '今天': 'jin tian',
    '休息': 'xiu xi',
    '会': 'hui',
    '你': 'ni',
    '你们': 'ni men',
    '修改': 'xiu gai',
    '充电': 'chong dian',
    '先': 'xian',
    '内容': 'nei rong',
    '再说': 'zai shuo',
    '准备': 'zhun bei',
    '分析': 'fen xi',
    '刚刚': 'gang gang',
    '到了': 'dao le',
    '办': 'ban',
    '加班': 'jia ban',
    '原因': 'yuan yin',
    '去': 'qu',
    '发送': 'fa song',
    '可以': 'ke yi',
    '同步': 'tong bu',
    '后': 'hou',
    '吗': 'ma',
    '听听': 'ting ting',
    '呀': 'ya',
    '啊': 'a',
    '啦': 'la',
    '回事': 'hui shi',
    '在': 'zai',
    '在哪': 'zai na',
    '地点': 'di dian',
    '处理': 'chu li',
    '备份': 'bei fen',
    '大家': 'da jia',
    '天气': 'tian qi',
    '好': 'hao',
    '好的': 'hao de',
    '好看': 'hao kan',
    '安排': 'an pai',
    '就是': 'jiu shi',
    '已经': 'yi jing',
    '开始': 'kai shi',
    '怎么': 'zen me',
    '怎么样': 'zen me yang',
    '情况': 'qing kuang',
    '想': 'xiang',
    '意思': 'yi si',
    '我们': 'wo men',
    '我是': 'wo shi',
    '打开': 'da kai',
    '提交': 'ti jiao',
    '支持': 'zhi chi',
    '收到': 'shou dao',
    '断了': 'duan le',
    '早上': 'zao shang',
    '时候': 'shi hou',
    '时间': 'shi jian',
    '明天': 'ming tian',
    '昨天': 'zuo tian',
    '是': 'shi',
    '晚上': 'wan shang',
    '更新': 'geng xin',
    '样': 'yang',
    '没电': 'mei dian',
    '玩': 'wan',
    '现在': 'xian zai',
    '用': 'yong',
    '的': 'de',
    '直接': 'zhi jie',
    '看看': 'kan kan',
    '知道': 'zhi dao',
    '给': 'gei',
    '编译': 'bian yi',
    '节点': 'jie dian',
    '要': 'yao',
    '觉得': 'jue de',
    '解决': 'jie jue',
    '计划': 'ji hua',
    '说': 'shuo',
    '请问': 'qing wen',
    '谢谢': 'xie xie',
    '资料': 'zi liao',
    '路上': 'lu shang',
    '还': 'hai',
    '这个': 'zhe ge',
    '这样': 'zhe yang',
    '进度': 'jin du',
    '连接': 'lian jie',
    '那': 'na',
    '部署': 'bu shu',
    '都': 'dou',
    '配置': 'pei zhi',
    '重启': 'chong qi',
    '链接': 'lian jie',
    '需求': 'xu qiu',
    '马上': 'ma shang',
}


def load_chinese_words(path: str) -> Dict[str, Tuple[float, str]]:
    words: Dict[str, Tuple[float, str]] = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or line.startswith("---") or line.startswith("..."):
                continue
            p = line.rstrip("\n").split("\t")
            if len(p) < 3:
                continue
            w, code = p[0], p[1]
            try:
                wt = float(p[2])
            except ValueError:
                continue
            if not w or not all("一" <= ch <= "鿿" for ch in w):
                continue
            if w not in words or wt > words[w][0]:
                words[w] = (wt, code)
    return words


def choose_split(w: str, words: Dict[str, Tuple[float, str]]) -> Optional[Tuple[str, str]]:
    if w not in words:
        return None
    wt = words[w][0]
    best = None
    best_s = -1.0
    for i in range(1, len(w)):
        l, r = w[:i], w[i:]
        if l not in words or r not in words:
            continue
        if len(r) == 1 and r in BOUND_RIGHT_SINGLE:
            continue
        s = math.log10(wt + 1) + (1.3 if len(l) >= 2 else 0.0) + (1.2 if len(r) >= 2 else 0.0)
        if s > best_s:
            best_s, best = s, (l, r)
    return best


def build_pairs(
    words: Dict[str, Tuple[float, str]],
    min_phrase_weight: float = 100,
    max_per_head: int = 8,
    use_curated: bool = True,
) -> Dict[str, List[Tuple[str, int, str]]]:
    acc = defaultdict(Counter)
    phrases = sorted(
        [(w, wt) for w, (wt, _) in words.items() if 3 <= len(w) <= 6 and wt >= min_phrase_weight],
        key=lambda x: -x[1],
    )[:360000]
    for w, wt in phrases:
        sp = choose_split(w, words)
        if not sp:
            continue
        l, r = sp
        acc[l][r] += wt

    result: Dict[str, List[Tuple[str, int, str]]] = {}
    for l in sorted(acc.keys()):
        items = sorted(acc[l].items(), key=lambda kv: (-kv[1], kv[0]))
        merged: Dict[str, int] = {}
        max_s = items[0][1] if items and items[0][1] > 0 else 1.0
        for rank, (r, s) in enumerate(items[: max_per_head * 8]):
            merged[r] = max(100, round(2000 * s / max_s) - rank)
        if use_curated and l in CURATED:
            for idx, r in enumerate(CURATED[l]):
                merged[r] = 6000 - idx * 500
        ordered = sorted(merged.items(), key=lambda kv: (-kv[1], kv[0]))[:max_per_head]
        out: List[Tuple[str, int, str]] = []
        for r, wt in ordered:
            code = words[r][1] if r in words else CURATED_CODES.get(r, "")
            if not code or r == "$" or l == "$":
                continue
            out.append((r, int(wt), code))
        if out:
            result[l] = out

    if use_curated:
        for l, cands in CURATED.items():
            if l in result:
                continue
            out = []
            for idx, r in enumerate(cands[:max_per_head]):
                code = words[r][1] if r in words else CURATED_CODES.get(r, "")
                if code:
                    out.append((r, 6000 - idx * 500, code))
            if out:
                result[l] = out
    return result


def render_text(pairs: Dict[str, List[Tuple[str, int, str]]]) -> str:
    lines = [
        "# 联想词库训练数据（由 tools/build_predict_corpus.py 从白霜词库自动生成，勿手改）",
        "# 格式: 上文词<TAB>下一词<TAB>权重<TAB>拼音码；不含 $ 开场占位词根。",
        "# 重新生成：python tools/build_predict_corpus.py（校验：--check）",
    ]
    for head in sorted(pairs.keys()):
        for cand, wt, code in pairs[head]:
            lines.append("%s\t%s\t%d\t%s" % (head, cand, wt, code))
    return "\n".join(lines) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只校验输出与当前生成结果一致")
    ap.add_argument("--dict", default=DEFAULT_DICT)
    ap.add_argument("--out", default=DEFAULT_OUT)
    args = ap.parse_args()

    words = load_chinese_words(args.dict)
    pairs = build_pairs(words)
    text = render_text(pairs)
    if args.check:
        with open(args.out, encoding="utf-8") as f:
            cur = f.read()
        if cur != text:
            print("predict.txt 未同步：请运行 python tools/build_predict_corpus.py")
            return 1
        print("predict.txt 已是最新 ✓（%d 个词头，%d 字节）" % (len(pairs), len(text.encode("utf-8"))))
        return 0
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("已生成 predict.txt：%d 个词头，%d 字节" % (len(pairs), len(text.encode("utf-8"))))
    return 0


if __name__ == "__main__":
    sys.exit(main())
