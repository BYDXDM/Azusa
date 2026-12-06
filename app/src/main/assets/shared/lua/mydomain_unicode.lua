-- 查字候选：中文模式下打 u4e00 出「一」，打 u00e9 出「é」。
--
-- 触发码 u + 4~6 位十六进制码位，是 Rime 圈里的通行写法。u 本身是合法 initial，
-- 后面的十六进制位里有数字，靠 mydomain.custom.yaml 把 0-9 放进 speller/alphabet
-- 才进得了 composition（数字不是 initial，所以段首打数字仍然是直接上屏）。
--
-- 不引码表：码位 → UTF-8 字节自己算（string.char 拼），也就不存在查不到表的问题。
-- 权重压到拼音候选下面（mydomain_unicode/initial_quality）。

local QUALITY = 0.15

local function init(env)
  local ok, quality = pcall(function()
    return env.engine.schema.config:get_double(env.name_space .. "/initial_quality")
  end)
  if ok and type(quality) == "number" and quality >= 0 then
    QUALITY = quality
  end
end

-- 码位 → UTF-8 字节串（U+0000..U+10FFFF，按 1/2/3/4 字节分档）
local function utf8_encode(codepoint)
  if codepoint < 0x80 then
    return string.char(codepoint)
  elseif codepoint < 0x800 then
    return string.char(
      0xC0 + math.floor(codepoint / 0x40),
      0x80 + codepoint % 0x40)
  elseif codepoint < 0x10000 then
    return string.char(
      0xE0 + math.floor(codepoint / 0x1000),
      0x80 + math.floor(codepoint / 0x40) % 0x40,
      0x80 + codepoint % 0x40)
  end
  return string.char(
    0xF0 + math.floor(codepoint / 0x40000),
    0x80 + math.floor(codepoint / 0x1000) % 0x40,
    0x80 + math.floor(codepoint / 0x40) % 0x40,
    0x80 + codepoint % 0x40)
end

-- 控制字符和代理对（U+D800..U+DFFF）都不是合法字符，不出候选
local function is_printable(codepoint)
  if codepoint < 0x20 or codepoint > 0x10FFFF then
    return false
  end
  if codepoint >= 0x7F and codepoint <= 0x9F then
    return false
  end
  return not (codepoint >= 0xD800 and codepoint <= 0xDFFF)
end

local function translator(input, seg)
  local hex = input:match("^u(%x%x%x%x%x?%x?)$")
  if not hex then
    return
  end
  local codepoint = tonumber(hex, 16)
  if not codepoint or not is_printable(codepoint) then
    return
  end
  local cand = Candidate("unicode", seg.start, seg._end, utf8_encode(codepoint),
    string.format("U+%04X", codepoint))
  cand.quality = QUALITY
  yield(cand)
end

return { init = init, func = translator }
