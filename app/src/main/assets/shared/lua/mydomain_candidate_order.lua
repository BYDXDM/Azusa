-- Keep rare extended Han single-character candidates behind stronger ordinary ones.
-- Drop Latin-only candidates produced by script translators through pinyin
-- abbreviation / sentence composition (e.g. "seng" -> Shadowsocks嗯GitHub),
-- while keeping exact Latin input (clash -> Clash) and table candidates.
local WINDOW_SIZE = 16

local SCRIPT_TYPES = {
  phrase = true,
  sentence = true,
  completion = true,
  user_phrase = true,
}

local function has_han(text)
  if not utf8 or type(utf8.codes) ~= "function" then
    return true
  end
  local ok, iter, state, init = pcall(utf8.codes, text)
  if not ok then
    return true
  end
  for _, cp in iter, state, init do
    if
      (cp >= 0x3400 and cp <= 0x4DBF)
      or (cp >= 0x4E00 and cp <= 0x9FFF)
      or (cp >= 0xF900 and cp <= 0xFAFF)
      or cp >= 0x20000
    then
      return true
    end
  end
  return false
end

local function has_latin(text)
  return string.find(text, "[A-Za-z]") ~= nil
end

local function should_drop(cand, raw_input)
  if type(cand.text) ~= "string" or cand.text == "" then
    return false
  end
  local kind = string.lower(tostring(cand.type or ""))
  if not SCRIPT_TYPES[kind] then
    return false
  end
  -- Keep exact Latin input (case-insensitive), e.g. clash -> Clash, ba -> BA.
  if string.lower(cand.text) == string.lower(raw_input or "") then
    return false
  end
  if kind == "sentence" then
    -- Script translators compose sentences from Latin entries via pinyin
    -- abbreviation, e.g. "seng" -> Shadowsocks嗯GitHub. Drop mixed sentences
    -- that contain Latin letters but are not the literal input.
    return has_latin(cand.text)
  end
  if has_han(cand.text) then
    return false
  end
  local ok_len, length = pcall(utf8.len, cand.text)
  if not ok_len or not length or length < 2 then
    return false
  end
  return true
end

local function is_protected(cand)
  local kind = string.lower(tostring(cand.type or ""))
  return string.find(kind, "custom", 1, true) ~= nil
    or string.find(kind, "user", 1, true) ~= nil
    or string.find(kind, "sentence", 1, true) ~= nil
end

local function is_target(cand)
  if is_protected(cand) or type(cand.text) ~= "string" or cand.text == "" then
    return false
  end
  if not utf8 or type(utf8.len) ~= "function" or type(utf8.codepoint) ~= "function" then
    return false
  end
  local ok_len, length = pcall(utf8.len, cand.text)
  if not ok_len or length ~= 1 then
    return false
  end
  local ok_codepoint, codepoint = pcall(utf8.codepoint, cand.text)
  if not ok_codepoint or type(codepoint) ~= "number" then
    return false
  end
  return (codepoint >= 0x3400 and codepoint <= 0x4DBF) or codepoint > 0xFFFF
end

local function emit_window(window)
  local qualities = {}
  for i, item in ipairs(window) do
    local quality = tonumber(item.cand.quality)
    if not quality or quality ~= quality then
      for _, original in ipairs(window) do
        yield(original.cand)
      end
      return
    end
    qualities[i] = quality
  end

  local demoted = {}
  for i, item in ipairs(window) do
    if is_target(item.cand) then
      for j, other in ipairs(window) do
        if not is_target(other.cand) and qualities[j] > qualities[i] then
          demoted[i] = true
          break
        end
      end
    end
  end

  for i, item in ipairs(window) do
    if not demoted[i] then
      yield(item.cand)
    end
  end
  for i, item in ipairs(window) do
    if demoted[i] then
      yield(item.cand)
    end
  end
end

return function(input, env)
  local raw_input = ""
  if env and env.engine and env.engine.context then
    raw_input = env.engine.context.input or ""
  end
  local window = {}
  for cand in input:iter() do
    if not should_drop(cand, raw_input) then
      window[#window + 1] = { cand = cand }
      if #window == WINDOW_SIZE then
        emit_window(window)
        window = {}
      end
    end
  end
  if #window > 0 then
    emit_window(window)
  end
end
