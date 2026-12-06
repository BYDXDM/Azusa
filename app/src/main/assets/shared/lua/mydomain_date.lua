-- 日期时间候选：中文模式下打 rq1..rq4 各出一种写法。
--
-- 触发码为什么带数字：rq 本身是合法简拼（人群、热情、日期…），单写 rq 时拼音候选
-- 一定排在前面，日期候选再高也挤不进候选栏（真机实测 10 条全被拼音占满）。带一位
-- 数字后 "rq1" 不再是合法拼音，就不存在竞争——与 =1+2、u4e00、rm1234.5 同一套约定。
--     rq1 -> 2026-12-06            日期
--     rq2 -> 2026年12月6日 星期日   长日期
--     rq3 -> 14:50                 时间
--     rq4 -> 2026-12-06 14:50:21    日期时间
-- 权重仍由 mydomain.custom.yaml 的 mydomain_date/initial_quality 控制（默认 0.15），
-- 现在没有对手，这个值只用来和其它 lua 候选排先后。
--
-- 英文模式（ascii_mode 开）没有 composition，按键由 ascii_composer 直接上屏，
-- 本脚本天然不参与——这是有意的，否则打英文时敲 rq 会冒出中文日期。

local QUALITY = 0.15
local WEEKDAY = { "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六" }

local function init(env)
  local ok, quality = pcall(function()
    return env.engine.schema.config:get_double(env.name_space .. "/initial_quality")
  end)
  if ok and type(quality) == "number" and quality >= 0 then
    QUALITY = quality
  end
end

local function translator(input, seg)
  local which = tonumber(input:match("^rq([1-4])$") or "")
  if not which then
    return
  end
  local now = os.time()
  local year = tonumber(os.date("%Y", now))
  local month = tonumber(os.date("%m", now))
  local day = tonumber(os.date("%d", now))
  local weekday = WEEKDAY[tonumber(os.date("%w", now)) + 1]
  local items = {
    { text = string.format("%04d-%02d-%02d", year, month, day), comment = "日期" },
    { text = string.format("%d年%d月%d日 %s", year, month, day, weekday), comment = "长日期" },
    { text = os.date("%H:%M", now), comment = "时间" },
    { text = os.date("%Y-%m-%d %H:%M:%S", now), comment = "日期时间" },
  }
  local item = items[which]
  if not item then
    return
  end
  local cand = Candidate("date", seg.start, seg._end, item.text, item.comment)
  cand.quality = QUALITY
  yield(cand)
end

return { init = init, func = translator }
