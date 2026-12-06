-- 算式候选：中文模式下打 =1+2*3 出 7。
--
-- 为什么触发码是 = 而不是数字：speller.cc:100-115 的规则是「非 initials 的字符
-- 在段首一律 kNoop」，而数字不能进 initials（进去以后中文模式打 1 就不再是直接
-- 上屏，而是起一个 group，候选栏也抢不到数字键选词）。= 进了 initials（见
-- mydomain.custom.yaml 的 speller/initials），所以 = 能起头，后面的数字和运算符
-- 跟在 = 后面（前一个字符属于 alphabet 且不属于 finals，speller.cc:57-69 放行）。
-- 代价：中文模式下单独按 = 会起一个空算式 group，需要再按空格/选候选才上屏；
-- 符号面板的 = 是 ascii_mode 键盘，由 ascii_composer 直接上屏，不受影响。
--
-- 只读不写：自己写递归下降解析器，不用 load()/dofile 这类会执行任意代码的东西。
-- % 按「百分号」解释（50% → 0.5），不是取模；除数为 0 或语法不完整时不出候选。

local QUALITY = 0.15

local function init(env)
  local ok, quality = pcall(function()
    return env.engine.schema.config:get_double(env.name_space .. "/initial_quality")
  end)
  if ok and type(quality) == "number" and quality >= 0 then
    QUALITY = quality
  end
end

local function make_number(v)
  if v ~= v or v == math.huge or v == -math.huge then
    return nil
  end
  -- %.10g：7.0 出 "7"，1/3 出 "0.3333333333"，0.1+0.2 出 "0.3"
  return string.format("%.10g", v)
end

local function skip_spaces(text, i)
  while text:sub(i, i) == " " do
    i = i + 1
  end
  return i
end

local parse_expression

local function parse_number(text, i)
  local start = i
  while text:sub(i, i):match("%d") do
    i = i + 1
  end
  if text:sub(i, i) == "." then
    i = i + 1
    while text:sub(i, i):match("%d") do
      i = i + 1
    end
  end
  local literal = text:sub(start, i - 1)
  if literal == "" or literal == "." then
    return nil, i, "缺少数字"
  end
  return tonumber(literal), i
end

local function parse_primary(text, i)
  i = skip_spaces(text, i)
  local ch = text:sub(i, i)
  if ch == "(" then
    local value, next_index, err = parse_expression(text, i + 1)
    if not value then
      return nil, i, err
    end
    next_index = skip_spaces(text, next_index)
    if text:sub(next_index, next_index) ~= ")" then
      return nil, next_index, "括号不配对"
    end
    return value, next_index + 1
  end
  if ch == "-" then
    local value, next_index, err = parse_primary(text, i + 1)
    if not value then
      return nil, i, err
    end
    return -value, next_index
  end
  if ch == "+" then
    return parse_primary(text, i + 1)
  end
  return parse_number(text, i)
end

-- 一元运算 + 百分号后缀：50% → 0.5
local function parse_factor(text, i)
  local value, next_index, err = parse_primary(text, i)
  if not value then
    return nil, next_index, err
  end
  while true do
    local j = skip_spaces(text, next_index)
    if text:sub(j, j) == "%" then
      value = value / 100
      next_index = j + 1
    else
      return value, next_index
    end
  end
end

-- 乘除
local function parse_term(text, i)
  local value, next_index, err = parse_factor(text, i)
  if not value then
    return nil, next_index, err
  end
  while true do
    local j = skip_spaces(text, next_index)
    local op = text:sub(j, j)
    if op == "*" or op == "/" then
      local rhs, after, rhs_err = parse_factor(text, j + 1)
      if not rhs then
        return nil, j, rhs_err
      end
      if op == "*" then
        value = value * rhs
      else
        if rhs == 0 then
          return nil, j, "除数为 0"
        end
        value = value / rhs
      end
      next_index = after
    else
      return value, next_index
    end
  end
end

-- 加减
parse_expression = function(text, i)
  local value, next_index, err = parse_term(text, i)
  if not value then
    return nil, next_index, err
  end
  while true do
    local j = skip_spaces(text, next_index)
    local op = text:sub(j, j)
    if op == "+" or op == "-" then
      local rhs, after, rhs_err = parse_term(text, j + 1)
      if not rhs then
        return nil, j, rhs_err
      end
      if op == "+" then
        value = value + rhs
      else
        value = value - rhs
      end
      next_index = after
    else
      return value, next_index
    end
  end
end

local OPERATORS = "+-*/().%"

local function is_expression_char(ch)
  return ch:match("%d") ~= nil or OPERATORS:find(ch, 1, true) ~= nil
end

local function translator(input, seg)
  local expression = input
  if expression:sub(1, 1) == "=" then
    expression = expression:sub(2)
  end
  if expression == "" or expression:match("%d") == nil then
    return
  end
  for index = 1, #expression do
    if not is_expression_char(expression:sub(index, index)) then
      return
    end
  end
  local value, next_index, err = parse_expression(expression, 1)
  if not value or err then
    return
  end
  if skip_spaces(expression, next_index) <= #expression then
    return
  end
  local text = make_number(value)
  if not text then
    return
  end
  local cand = Candidate("calc", seg.start, seg._end, text, "算式 " .. expression .. "=")
  cand.quality = QUALITY
  yield(cand)
end

return { init = init, func = translator }
