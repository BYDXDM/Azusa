-- 金额大写候选：中文模式下打 rm1234.5 出「壹仟贰佰叁拾肆元伍角」。
--
-- 触发码 rm 后面必须跟数字（rm 本身是「人民」的简拼，只打 rm 不出候选，
-- 所以不会跟简拼抢——简拼候选照常排在上面）。
--
-- 分档：整数部分按 4 位一节（个/万/亿/万亿）算，零的处理走「节内待补零 +
-- 跨节补零」两条规则，见 upper_section / upper_integer。超过 16 位整数不出候选。
-- 小数只认 1~2 位（角/分）；再多位不猜，避免四舍五入算错钱。
-- 权重压到拼音候选下面（mydomain_rmb/initial_quality）。

local QUALITY = 0.15
local DIGITS = { "零", "壹", "贰", "叁", "肆", "伍", "陆", "柒", "捌", "玖" }
local UNITS = { "", "拾", "佰", "仟" }
local SECTIONS = { "", "万", "亿", "万亿" }

local function init(env)
  local ok, quality = pcall(function()
    return env.engine.schema.config:get_double(env.name_space .. "/initial_quality")
  end)
  if ok and type(quality) == "number" and quality >= 0 then
    QUALITY = quality
  end
end

-- 一节（1~4 位数字）转大写，节内的零只留一个
local function upper_section(section)
  local out = ""
  local pending_zero = false
  local length = #section
  for index = 1, length do
    local digit = tonumber(section:sub(index, index))
    local unit = UNITS[length - index + 1]
    if digit == 0 then
      if out ~= "" then
        pending_zero = true
      end
    else
      if pending_zero then
        out = out .. "零"
        pending_zero = false
      end
      out = out .. DIGITS[digit + 1] .. unit
    end
  end
  return out
end

-- 整数部分转大写；全 0 返回 ""，位数超限返回 nil
local function upper_integer(digits)
  digits = digits:gsub("^0+", "")
  if digits == "" then
    return ""
  end
  if #digits > 16 then
    return nil
  end
  local sections = {}
  local index = #digits
  while index > 0 do
    local start = index - 3
    if start < 1 then
      start = 1
    end
    table.insert(sections, 1, digits:sub(start, index))
    index = start - 1
  end

  local out = ""
  local pending_zero = false
  for position, section in ipairs(sections) do
    local text = upper_section(section)
    if text == "" then
      -- 整节为 0：后面还有非零节时补一个零（100000001 → 壹亿零壹）
      if out ~= "" then
        pending_zero = true
      end
    else
      if out ~= "" and (pending_zero or section:sub(1, 1) == "0") then
        out = out .. "零"
      end
      out = out .. text .. SECTIONS[#sections - position + 1]
      pending_zero = false
    end
  end
  return out
end

local function upper_amount(integer_digits, jiao, fen)
  local upper = upper_integer(integer_digits)
  if not upper then
    return nil
  end
  local integer_is_zero = upper == ""
  local out = ""
  if not integer_is_zero then
    out = upper .. "元"
  end
  if jiao == 0 and fen == 0 then
    if integer_is_zero then
      out = "零元"
    end
    return out .. "整"
  end
  if jiao ~= 0 then
    out = out .. DIGITS[jiao + 1] .. "角"
  elseif not integer_is_zero then
    out = out .. "零"
  end
  if fen ~= 0 then
    out = out .. DIGITS[fen + 1] .. "分"
  end
  return out
end

local function translator(input, seg)
  local integer_digits, decimals = input:match("^rm(%d+)$")
  if not integer_digits then
    integer_digits, decimals = input:match("^rm(%d+)%.(%d%d?)$")
  end
  if not integer_digits then
    return
  end
  local jiao = 0
  local fen = 0
  if decimals then
    jiao = tonumber(decimals:sub(1, 1)) or 0
    fen = tonumber(decimals:sub(2, 2)) or 0
  end
  local text = upper_amount(integer_digits, jiao, fen)
  if not text then
    return
  end
  local cand = Candidate("rmb", seg.start, seg._end, text, "金额大写")
  cand.quality = QUALITY
  yield(cand)
end

return { init = init, func = translator }
