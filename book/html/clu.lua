-- Pandoc filter for the HTML version of the book.  It colors the CLU
-- listings as the LaTeX listings style does (preamble.tex): reserved words,
-- names of types, comments, strings and characters each get a class for the
-- style sheet (html/style.css).  The two word lists are read from
-- preamble.tex, so the PDF and the HTML version cannot differ.  The filter
-- also marks program output and shell sessions, gives the boxes (pitfall,
-- comparison) their headings, and letters the appendices.

local keywords, types = {}, {}
do
  local f = assert(io.open("preamble.tex"))
  local text = f:read("a")
  f:close()
  local function words(class, into)
    local list = text:match("morekeywords=%[" .. class .. "%]{([^}]*)}")
    for w in list:gmatch("[%w_]+") do into[w] = true end
  end
  words("1", keywords)
  words("2", types)
end

local function esc(s)
  return (s:gsub("&", "&amp;"):gsub("<", "&lt;"):gsub(">", "&gt;"))
end

local function span(class, s)
  return '<span class="' .. class .. '">' .. esc(s) .. "</span>"
end

-- The text of a CLU fragment as HTML.
local function clu(src)
  local out, i, n = {}, 1, #src
  while i <= n do
    local c = src:sub(i, i)
    if c == "%" then                      -- comment, to the end of the line
      local j = src:find("\n", i, true) or (n + 1)
      out[#out + 1] = span("comment", src:sub(i, j - 1))
      i = j
    elseif c == '"' or c == "'" then      -- string or character, \ escapes
      local j = i + 1
      while j <= n and src:sub(j, j) ~= c and src:sub(j, j) ~= "\n" do
        if src:sub(j, j) == "\\" then j = j + 2 else j = j + 1 end
      end
      out[#out + 1] = span("string", src:sub(i, j))
      i = j + 1
    elseif c:match("[%a_]") then
      local w = src:match("^[%w_]+", i)
      local lower = w:lower()
      if keywords[lower] then
        out[#out + 1] = span("keyword", w)
      elseif types[lower] then
        out[#out + 1] = span("type", w)
      else
        out[#out + 1] = esc(w)
      end
      i = i + #w
    else
      out[#out + 1] = esc(c)
      i = i + 1
    end
  end
  return table.concat(out)
end

function CodeBlock(el)
  local style = el.attributes["style"]
  local language = el.attributes["language"]
  if style == "output" or style == "shell" or (language and language ~= "CLU") then
    return pandoc.RawBlock("html", '<pre class="' .. (style or "other") .. '"><code>' .. esc(el.text) .. "</code></pre>")
  end
  local class = (style == "heading" or style == "grammar") and ("clu " .. style) or "clu"
  return pandoc.RawBlock("html", '<pre class="' .. class .. '"><code>' .. clu(el.text) .. "</code></pre>")
end

function Code(el)
  return pandoc.RawInline("html", '<code class="clu">' .. clu(el.text) .. "</code>")
end

-- The boxes of preamble.tex.  Pandoc does not know tcolorbox and keeps
-- the environments as blocks with their name as class.
local box_title = {pitfall = "Pitfall.", comparison = "Other languages."}

-- The description of a library operation (the opdesc environment of
-- preamble.tex) is a list environment with one empty item label, which
-- pandoc keeps as a Div of class list beginning with an empty paragraph.
local function is_blank(block)
  if block.t ~= "Para" and block.t ~= "Plain" then
    return false
  end
  return pandoc.utils.stringify(block):match("^%s*$") ~= nil
end

function Div(el)
  if el.classes:includes("thebibliography") then
    return make_bibliography()
  end
  if el.classes:includes("list") then
    if el.content[1] and is_blank(el.content[1]) then
      el.content:remove(1)
    end
    el.classes = pandoc.List {"opdesc"}
    return el
  end
  for class, title in pairs(box_title) do
    if el.classes:includes(class) then
      local first = el.content[1]
      if first and (first.t == "Para" or first.t == "Plain") then
        first.content:insert(1, pandoc.Space())
        first.content:insert(1, pandoc.Strong(pandoc.Str(title)))
      else
        el.content:insert(1, pandoc.Para(pandoc.Strong(pandoc.Str(title))))
      end
      el.classes = pandoc.List {"box", class}
      return el
    end
  end
end

-- Appendices: the LaTeX source numbers them A, B, ... after \appendix,
-- which pandoc ignores. Their chapter labels begin with "app-"; they are
-- given the letters here and left out of the section numbering.
-- The sections of an appendix are numbered B.1, B.2, ... and their
-- numbered subsections B.1.1, ...; they are numbered here as well.
local appendix = 0
local appendix_letter = {}
local current_letter = nil
local section, subsection = 0, 0
function Header(el)
  if el.level == 1 then
    current_letter = nil
    if el.identifier:match("^app%-") then
      appendix = appendix + 1
      local letter = string.char(64 + appendix)
      appendix_letter[el.identifier] = letter
      current_letter = letter
      section, subsection = 0, 0
      el.classes:insert("unnumbered")
      table.insert(el.content, 1, pandoc.Str("Appendix " .. letter .. ": "))
      return el
    end
  elseif current_letter and not el.classes:includes("unnumbered") then
    local number
    if el.level == 2 then
      section, subsection = section + 1, 0
      number = current_letter .. "." .. section
    elseif el.level == 3 then
      subsection = subsection + 1
      number = current_letter .. "." .. section .. "." .. subsection
    end
    if number then
      if el.identifier ~= "" then
        appendix_letter[el.identifier] = number
      end
      el.classes:insert("unnumbered")
      table.insert(el.content, 1, pandoc.Space())
      table.insert(el.content, 1, pandoc.Str(number))
      return el
    end
  end
end

-- A reference to an appendix, or to a section of one, shows its letter
-- or number, not the chapter number that pandoc counts on through the
-- appendices.
function Pandoc(doc)
  return doc:walk {
    Link = function(el)
      local letter = appendix_letter[el.attributes["reference"] or ""]
      if letter and el.attributes["reference-type"] == "ref" then
        el.content = {pandoc.Str(letter)}
        return el
      end
    end
  }
end

-- The bibliography.  Pandoc keeps neither the labels of \bibitem nor the
-- citations, so the entries are read from chapters/biblio.tex here: a
-- citation becomes a link to its entry, with the entry's label as text,
-- and the thebibliography block is rebuilt from the entries.
local bib, bib_order = {}, {}
do
  local f = assert(io.open("chapters/biblio.tex"))
  local text = f:read("a")
  f:close()
  text = text:gsub("\\end{thebibliography}.*$", "")
  local pos = text:find("\\bibitem", 1, true)
  while pos do
    local next_pos = text:find("\\bibitem", pos + 1, true)
    local entry = text:sub(pos, (next_pos or (#text + 1)) - 1)
    local label, key, body = entry:match("^\\bibitem%[(.-)%]{([^}]*)}(.*)$")
    body = body:gsub("\\newblock", " ")
    local label_text = pandoc.utils.stringify(pandoc.read(label, "latex"))
    local blocks = pandoc.read(body, "latex").blocks
    bib[key] = {label = label_text, body = blocks[1] and blocks[1].content or {}}
    bib_order[#bib_order + 1] = key
    pos = next_pos
  end
end

function Cite(el)
  local out = pandoc.List {pandoc.Str("[")}
  for i, c in ipairs(el.citations) do
    if i > 1 then out:insert(pandoc.Str("; ")) end
    local entry = bib[c.id]
    out:insert(pandoc.Link(entry and entry.label or c.id, "#bib-" .. c.id))
    if c.suffix and #c.suffix > 0 then
      out:insert(pandoc.Str(", " .. pandoc.utils.stringify(c.suffix):gsub("^,%s*", "")))
    end
  end
  out:insert(pandoc.Str("]"))
  return out
end

function make_bibliography()
  local blocks = pandoc.List {
    pandoc.Header(1, "Bibliography", pandoc.Attr("bibliography", {"unnumbered"}))
  }
  for _, key in ipairs(bib_order) do
    local entry = bib[key]
    local inlines = pandoc.List {
      pandoc.Span(pandoc.Strong("[" .. entry.label .. "]"), pandoc.Attr("bib-" .. key)),
      pandoc.Space()
    }
    inlines:extend(entry.body)
    blocks:insert(pandoc.Para(inlines))
  end
  return blocks
end

-- The license, which the PDF gives on the title page (\publishers in
-- book.tex, which pandoc does not read), under the title of the HTML book.
function Meta(m)
  local url = "https://creativecommons.org/publicdomain/zero/1.0/"
  m["abstract-title"] = "License"
  m.abstract = pandoc.MetaBlocks {
    pandoc.Para {
      pandoc.Str("This book is dedicated to the public domain under the "),
      pandoc.Link("Creative Commons CC0 1.0 Universal Public Domain Dedication", url),
      pandoc.Str(".")
    }
  }
  return m
end
