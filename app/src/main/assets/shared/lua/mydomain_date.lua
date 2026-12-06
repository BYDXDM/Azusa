-- 日期时间候选：中文模式下打 rq 出今天的三四种写法。
--
-- 触发码 rq 取「日期」的简拼，本来是合法简拼（rm=人民、rq=日期…），所以候选
-- 权重必须压到拼音候选下面：见 mydomain.custom.yaml 的
--     mydomain_date/initial_quality: 0.15
-- 本脚本在 init 里读这个值，读不到就用 0.15 兜底。lua_translator 不像内置
-- translator 那样自动读 initial_quality（translator_commons.cc:126），只能自己读。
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
  if input ~= "rq" then
    return
  end
  local now = os.time()
  local year = tonumber(os.date("%Y", now))
  local month = tonumber(os.date("%m", now))
  local day = tonumber(os.date("%d", now))
  local weekday = WEEKDAY[tonumber(os.date("%w", now)) + 1]
  local items = {
    { text = string.format("%04d-%02d-%02d", year, month, day), comment = "日期" },
    { text = string.format("%d年%d月%d日 %s", year, month, day, weekday), comment = "日期" },
    { text = os.date("%H:%M", now), comment = "时间" },
    { text = os.date("%Y-%m-%d %H:%M:%S", now), comment = "日期时间" },
  }
  for index, item in ipairs(items) do
    local cand = Candidate("date", seg.start, seg._end, item.text, item.comment)
    -- 同一翻译器内部按产出顺序递减，保证「先产出的排在上面」
    cand.quality = QUALITY - index * 0.001
    yield(cand)
  end
end

return { init = init, func = translator }
