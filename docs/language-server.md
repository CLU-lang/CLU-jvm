# CLU in VS Code: extension and language server

Editor support for CLU has two parts:

1. A VS Code extension with syntax highlighting, editing rules, snippets and a
   command that runs the current file (section 3).
2. A language server in Java that the extension starts. It reports problems
   while the user types, and offers an outline, hover, go to definition, find
   references, highlighting, completion, signature help, rename, semantic
   tokens, formatting, a call hierarchy, folding and selection ranges, links
   on include files, a workspace symbol search, go to type definition and
   linked editing of `end` names (section 4).

This document describes both and the reasons for their design. The debugger
has a document of its own (`docs/debugger.md`).

## 1. Goals and constraints

- **The same judgment as the compiler.** The server runs the front end that
  `clu --check` runs: the same lexer, parser and checker, with the same
  messages. A program that the editor shows without errors is accepted by
  `clu`, and the other way round.
- **No dependency in the server.** Like the parser, the server is plain Java on
  JDK 25: JSON, the JSON-RPC framing and the protocol types are written by
  hand. The protocol subset the server needs is small.
- **The front end stays independent.** `org.clu.lsp` uses `org.clu.source`,
  `diag`, `lex`, `parse`, `ast` and `sema`, never `interp`, `ir`, `jvm` or `rt`.
  A test checks the imports.
- **Robust on broken text.** Most of the time the text in the editor does not
  parse. The front end already returns a tree and diagnostics for any input
  and never throws; the server must keep that promise under every edit, and a
  failure in one request must not stop the server.
- **The client is small.** It starts the server, passes settings, offers the
  run command and shows the bundled library sources. Everything about the
  language lives in the server or in the grammar.

## 2. Layout

```
vscode/                          the extension
  package.json                   manifest: language, grammar, settings, commands
  package-lock.json
  extension.js                   client: starts the server, run command, library documents
  java.js                        checks the version of the Java runtime
  language-configuration.json    comments, brackets, indentation
  syntaxes/clu.tmLanguage.json   TextMate grammar
  snippets/clu.json              proc, iter, cluster, for, if, tagcase, except
  test/grammar/*.clu             grammar snapshot tests
  test/unit/*.test.js            unit tests of the client (node:test)
  README.md, CHANGELOG.md, .vscodeignore
  tools/copy-server.js           copies the jar and the license for packaging
  server/                        generated: clu-jvm.jar for the .vsix (not in Git)
src/main/java/org/clu/lsp/       the server
src/test/java/org/clu/lsp/       its tests
```

`vscode/node_modules/`, `vscode/server/` and `*.vsix` go into `.gitignore`.

**Client dependencies:** `vscode-languageclient` (runtime). **Development dependencies:** `@vscode/vsce` (packaging)
and `vscode-tmgrammar-test` (grammar snapshot tests). The server has no
dependencies besides JUnit for its tests.

## 3. The extension

### 3.1 Manifest

- Language id `clu`, alias `CLU`, file extensions `.clu`, `.spc` and `.equ`.
- Extension name `clu`, display name `CLU`, publisher `clu-jvm`, version
  `0.6.0`.
- `engines.vscode` at the version that `vscode-languageclient` 10 needs.
- **Defaults for CLU files** (`configurationDefaults`):
  - `files.encoding: iso88591`. CLU characters are 8 bits wide, and the
    front end reads files as ISO-8859-1. In UTF-8, a byte above 127 would
    otherwise turn into a different character in the editor.
  - `editor.insertSpaces: true`, `editor.tabSize: 4`.
  - `editor.linkedEditing: true`, which VS Code needs for linked editing
    (section 4.18); it is off by default.

### 3.2 Settings

| Setting | Default | Meaning |
|---|---|---|
| `clu.java` | `JAVA_HOME/bin/java`, else `java` | the Java runtime, JDK 25 or later; checked with `java -version` before use |
| `clu.server.jar` | the bundled `server/clu-jvm.jar` | another `clu-jvm.jar`, for example a development build |
| `clu.intBits` | `32` | width of `int`: `32` or `64`, as `--int-bits` |
| `clu.libraries` | `[]` | library units of the program: `.clu`/`.spc` files or directories, relative to the workspace folder, as `--lib` |
| `clu.trace.server` | `off` | protocol trace in the output channel |

`clu.libraries` is a resource setting, so a folder of a multi-root workspace
can have its own value. The client resolves the settings of every workspace
folder (library paths become absolute) and passes them to the server in the
`initializationOptions` of `initialize`. Changing a setting, or the set of
folders, restarts the server.

### 3.3 Grammar (`source.clu`)

The grammar follows the lexer (`org.clu.lex`):
- **Reserved words**, case-insensitive (`(?i)`), as in `TokenKind`, grouped
  into control words, declaration words, operator words (`cand`, `cor`) and
  constants (`true`, `false`, `nil`).
- **Built-in type names** `int`, `bool`, `char`, `string`, `real`, `null`,
  `any`, `type`, `array`, `sequence`, `record`, `struct`, `oneof`, `variant`,
  `proctype`, `itertype`, `cvt`, plus the library types (`stream`, `istream`,
  `file_name`, `date`, `pstream`, ...). These are generated from the bundled
  library, not typed in by hand.
- **Comments:** `%` to the end of the line.
- **Strings and characters:** `"..."` and `'c'`, with the escapes
  `\n \t \b \p \r \v \' \" \\`, `\ddd` and `\^c`, colored separately. An
  unterminated literal ends at the end of the line.
- **Numbers:** integers, and reals with a point and an exponent.
- **Operations:** in `type$op`, the type is colored as a type and `op` as a
  function. Definition headings (`name = proc`, `= iter`, `= cluster`) color
  the name as a definition.
- **Directives:** `# include`, `# extend`, `# normal`.
- **Signal names** after `signal`, `resignal`, `exit` and `when`, and in
  `signals (...)`. `when` starts only the arms of an `except` statement;
  `tagcase` arms start with `tag`.

**Tests:**
- Snapshot tests with `vscode-tmgrammar-test` (`npm test` in `vscode/`) over
  hand-written files that contain every token class.
- A Java test reads the grammar file and checks that every reserved word of
  `TokenKind` is in it, and that every library type is too. This way the grammar
  cannot drift from the lexer.

### 3.4 Editing rules (`language-configuration.json`)

- Line comment `%`; brackets `()`, `[]`, `{}`; auto-closing `"` and `'`
  outside strings and comments.
- **Indentation** follows the code layout of the project: `end` is aligned with the line
  that opens the construct.
  - Indent after a line that ends with `do`, `then`, `else`, `begin`, a
    heading (`proc ...`, `iter ...`, `cluster ... is ...`), `tagcase ...`,
    `except` and `when ...:`.
  - Outdent a line that starts with `end`, `else`, `elseif`, `when`,
    `others` or `except`.
  - The rules are checked by typing out a few solutions in the editor.
- Folding comes from the server (section 4.17). Without the server, VS Code
  folds by indentation, which this layout makes reliable.

### 3.5 Snippets

`proc`, `iter`, `cluster` (with `rep` and the usual operations), `for`, `if`,
`while`, `tagcase`, `except`, `start_up` with `po: stream := stream$primary_output()`.
The snippets use the project layout.

### 3.6 Commands

- **CLU: Run File** (editor title button, `Ctrl+F5` in CLU files): saves the
  file and runs
  `"<java>" -jar "<jar>" [--int-bits=64] [--lib X]... "<file>"`
  in a terminal named CLU. It uses the same settings as the server.
- **CLU: Restart Language Server.**

### 3.7 Packaging

1. `./mvnw package` builds `target/clu-jvm.jar`.
2. `npm ci` and then `npm run package` in `vscode/`: `tools/copy-server.js`
   copies the jar to `vscode/server/` and the license of the repository
   (Apache 2.0) next to the manifest, and `vsce package` writes
   `vscode/clu-0.6.0.vsix`, about 2 MB.

The extension is installed with `code --install-extension vscode/clu-0.6.0.vsix`.

## 4. The language server

### 4.1 Start and transport

- `clu --lsp` starts the server on stdin and stdout; `org.clu.cli.Main` only
  dispatches to `org.clu.lsp.Server`.
- The first thing the server does is keep the real stdout for the protocol and
  point `System.out` at stderr, so no stray output can corrupt the stream.
  Logging goes to stderr, which VS Code shows in the output channel.
- **Framing:** `Content-Length` headers in ASCII, bodies in UTF-8. The reader
  copes with partial reads, several messages in one read and an extra
  `Content-Type` header.
- **Threads:** one reader thread decodes messages and hands them to one worker
  thread, which does all the work in order. The worker owns all state, so
  there is no locking.
  - Analysis after a change waits 150 ms. Further changes in that time restart the wait.
  - A request that needs an analysis gets it at once for the latest text.
- **`$/cancelRequest`:** a request that has not started gets the answer
  `RequestCancelled`. A running one finishes, since every request is short.
- **Errors:** an unknown request gets `MethodNotFound`, and an unknown
  notification is ignored. An exception in a request is logged and answered with
  `InternalError`; the server keeps running.
- **Lifecycle:** `initialize`, `initialized`, `shutdown`, `exit`. The exit
  status is 0 after `shutdown`, else 1. If the client process dies, the stream
  ends and the server exits.
- **Capabilities:**
  - full text synchronization;
  - `publishDiagnostics`;
  - `documentSymbol` (hierarchical);
  - `hover`, `definition`, `references`, `documentHighlight`;
  - `completion` and `signatureHelp` (sections 4.11 and 4.12);
  - `prepareRename`, `rename` and `semanticTokens` (sections 4.13 and 4.14);
  - `workspace/didChangeWatchedFiles`: a library unit or include file that
    changes on disk while it is not open causes a new analysis of its readers;
  - `workspace/didChangeConfiguration` needs nothing, because the client
    restarts the server.

### 4.2 Package `org.clu.lsp`

| Class | Content |
|---|---|
| `Json` | parser and writer; values are `Map`, `List`, `String`, `Long`/`Double`, `Boolean`, `null` |
| `Transport` | framing, reading and writing messages |
| `Server` | dispatch, lifecycle, worker thread, debouncing, cancellation |
| `Documents` | open documents: URI, version, text |
| `LineMap` | LSP positions to offsets and back |
| `Workspace` | settings, units of a program, analyses, library unit cache |
| `Diagnostics` (feature) | diagnostics to protocol objects |
| `Outline`, `Hover`, `Navigation` | the features |
| `Completion`, `Scopes`, `Signatures` | completion, the names visible at a place, signature help |
| `Rename`, `SemanticTokens` | rename with its check, semantic tokens |
| `Labels` | fields, tags and exception names for references and highlighting |
| `Formatting` | formatting of documents and ranges, with `org.clu.format.Formatter` |
| `CallHierarchy` | callers and callees of a routine |
| `Ranges` | folding ranges and selection ranges |
| `Links` | document links on the file names of includes |
| `WorkspaceSymbols` | the workspace symbol search |
| `ClientIo` | URIs to paths and back, library documents |

`org.clu.ast` has a `Walker` that lists the children of every node of the
sealed hierarchies, and a `NodeFinder` that returns the path from the unit to
the innermost node at an offset. Hover, navigation and completion use them.

### 4.3 Documents and positions

- **Full text sync:** the largest solution has under 500 lines, so incremental
  sync is not worth it.
- **Line breaks:** LSP counts `\n`, `\r\n` and a lone `\r` as line ends,
  `SourceText` only `\n`. `LineMap` therefore keeps its own line table in LSP
  terms and converts through offsets. Positions past the end of a line or of
  the text are clamped.
- **Characters:** a LSP character is a UTF-16 unit, which is one Java `char`.
  The editor text is used as it is. Files the server reads itself (library
  units that are not open, include files) are read as ISO-8859-1, as by the
  compiler.

### 4.4 Programs: which units are analyzed together

For an open file F, the server analyzes:
- **F itself:** a program unit if it defines `start_up`, else a library unit.
- **The library units from `clu.libraries`:** expanded as the command line
  expands `--lib`. A `.clu` file is a library unit, a `.spc` file an interface
  unit, and a directory stands for its files. F itself is skipped.

The text of an open document takes precedence over the file on disk, also for
`# include` files (through a `SourceResolver` that asks `Documents` first).

**One expansion for CLI and server.** The expansion of `--lib` and the choice
of roles are in the front end (`org.clu.sema.LibraryFiles`), so that the
command line and the server cannot treat the same list of files differently.

**Compiled units** in `clu.libraries` (a directory of compiled units or a jar)
have no source text to check against; the server skips them with one error at
the top of the file. The run command passes them on to `clu`.

**When to analyze again:**
- A change in F analyzes F's program again.
- A change in a library unit analyzes again every open file whose program
  contains that unit.
- Parse results of library units are cached by path and text.
- The whole set is checked again each time, which is the simple form. Once
  the library is loaded, the slowest analysis of a golden source takes 3 ms
  (section 6), so the incremental scheme of `separate-compilation.md`
  (section 8) is not needed.

### 4.5 Diagnostics

- **Sources:** the lexical and syntactic problems from `ParseResult` and the
  semantic ones from `Analysis`.
- **Include files:** their problems go to the include file's own URI.
- **Library units:** their problems go to their own URI when they are open.
  If one is not open, the diagnostics of F get one error at the top that
  names the unit and the number of its errors, since a broken library unit
  produces confusing errors in F.
- **Form:** severity `Error` or `Warning`, source `clu`, and the same message
  text as `clu --check`.
- **Cascades after syntax errors.** The robustness test of section 6 broke
  1000 variants of golden sources. 774 of them had syntax errors, 2181 in all,
  and the analysis found 1315 more errors in them. Most of those are real
  consequences of the edit, such as a misspelled name, and worth showing. The
  real cascades sit on the line of the syntax error: the pieces of a broken
  `for` become the undefined names `fo` and `r`. So a semantic problem on a
  line with a syntax error is left out, and nothing else is. That shows 656 of
  the 1315. Hiding the semantic errors of a whole routine with a syntax error
  would also hide the misspellings elsewhere in it.

### 4.6 Outline

A hierarchical `documentSymbol`:
- clusters (`Class`) with their operations (`Method`);
- procedures and iterators (`Function`);
- equates (`Constant`);
- the `rep` and `own` variables of a cluster (`Field`).

The detail is the heading in CLU syntax, for example
`proc (n: int) returns (string) signals (overflow)`. The range is the whole
definition, the selection range is the name.

### 4.7 Hover

The `NodeFinder` returns the innermost node at the cursor. What hover shows
depends on that node:

| Node | Hover text |
|---|---|
| a name of a variable or parameter | `n: int`, with `own` or `argument` where it applies |
| a name of a routine or cluster | its heading in CLU syntax, with type parameters and `where` clauses |
| a name of an equate | `name = value` or the type |
| an operation `t$op` | the routine with the type arguments substituted, as the checker resolved it (`array[int]$addh: proctype (array[int], int)`) |
| an operator, `x.f`, `a[i]` or a sugared assignment | the operation behind it (`int$add`, `record[...]$get_f`) with its signature |
| any other expression | its type |

If the definition has comment lines directly above it, in a workspace file
or in the bundled library, hover shows them below the code block.

Types are printed in CLU syntax by `Type.toString()`, which the interface
writer uses too, so hover and interfaces spell types the same way. Headings of
routines are built from the same parts as in `InterfaceWriter`.

### 4.8 Go to definition

- **A name:** goes to the declaring name of its symbol, in a workspace file or
  an include file.
- **`t$op`, an operator or a sugared selection:** goes to the operation that the
  checker chose. For a user cluster, that is its `add`, `get_f` or `fetch`.
- **The bundled library:** its modules have no file on disk. A location in the
  library uses the URI `clu-library:/<resource name>`. The client registers a
  read-only `TextDocumentContentProvider` for that scheme and gets the text
  with the request `clu/libraryText`. `F12` on `array$addh` therefore opens
  the library interface at `addh`, highlighted as CLU.
- **Field names of structural types** (`record[a: int]`) have no single
  declaration, so go to definition does nothing on them. Hover on `x.f` shows
  the `get_f` operation with its type, and on a field of a user cluster it goes
  to the cluster's `get_f`.

**Go to type definition** (`textDocument/typeDefinition`) goes from a
variable, parameter, equate or expression to the declaration of its type:
- the clusters and type parameters of the program in the type, the outer type
  first, then the types inside it (type arguments, field types, argument and
  result types of routine types). `array[point]` leads to `point`,
  `table[string, point]` to `table` and `point`. Several answers open a list;
- the built-in types of `builtin.spc` count only if nothing else is found, so
  `array[int]` leads to `array` in the library;
- a selector type (`record[...]`) has no declaration; the equates of the
  program that name an equal type stand for it, such as the `rep` of a
  cluster. `cvt` leads to the `rep` of the cluster;
- a routine, `any` or an expression without a type give no answer.

### 4.9 References and highlighting

- **`references`:** every name in the units of the program whose symbol is the
  same object, every `t$op` and every operator that the checker resolved to that
  routine. The declaration is included if the client asks for it.
- **`documentHighlight`:** the same, in the current document. Declarations and
  assignment targets are marked `Write`, everything else `Read`.
- **Uses in the library:** for library routines, only uses in the units of the
  program are listed, not uses inside the library.

**Fields, tags and exception names** have no declaration and no symbol
(section 4.10). For them, `Labels` gives every occurrence a set of keys, and
two occurrences belong together if their key sets meet:

| occurrence | keys |
|---|---|
| a field name in a selector type, `x.a`, `x.a := v`, `T${a: v}`, the part after the prefix in `T$get_a`, `set_a`, `replace_a`, `make_a`, `is_a`, `value_a`, `change_a`, a tag in a `tagcase` arm | the selector type and the name |
| `signals (e)` in the heading of routine `r`, `signal e` in `r` | `e` of `r` |
| a when arm name `e` | the arm itself, and `e` of every routine whose `e` it catches |
| `resignal e` in `r` | `e` of `r`, and `e` of every routine whose `e` it passes on |
| `exit e` | the when arm that catches it |

- **Fields and tags** follow the language: selector types are equal by
  structure, so `record[a: int]` written in two units is one type, and the
  same field name in another type is not found. A type parameter belongs to
  its module, so `record[a: t]` in two modules are different types. Record
  and struct, or oneof and variant, with the same fields are different types.
- **Exceptions:** from a heading, the answer lists the routine's `signal`
  statements and every handler and `resignal` of the program that gets the
  exception from it; from a handler, the routines its exception comes from.
  The routine is named, not referenced, because the interface of a module
  and its implementation have different symbols. For a routine of the
  bundled library, the answer includes its heading in the library document.
  The checker records, for every when arm name and resignal name, the
  operations and exits whose exceptions reach it
  (`Analysis.exceptionSources`).
- **Not covered:** `failure`, which any invocation can signal, so a
  `when failure` arm stands only for itself; exceptions of procedure
  variables; `signals` in `proctype` types and the operations of `has`
  clauses, which belong to no single routine or type.
- **Highlight kinds:** field names in types, assignments, constructors, the
  `set_`, `replace_`, `make_` and `change_` operations, `signals` entries,
  `signal` and `exit` are `Write`; the rest is `Read`.
- **Rename** follows the same keys for fields and tags of a type written once,
  and for exits with their when arm; exceptions that routines signal are not
  renamed (section 4.13).
- **Measured** over all golden sources: a request takes about 0.3 ms (median),
  2 ms (99 %), at most 12 ms, the first one included.

### 4.10 Gaps in the symbol table

Hover, definition and references rely on `Analysis.symbol(Name)` and
`Analysis.denotation(Expr)`. `NavigationCorpusTest` lists every `Name` of the
golden sources that has no symbol, grouped by syntactic position. Of 162,654
names, 10,475 have none, by design or because they are handled through their
operation:

- **With a symbol, added for the language server:** `array` and `sequence`
  in types, which go to the specification clusters `array_` and `sequence_`;
  `rep` in types, which goes to the `rep` equate of the cluster; and the name
  after the final `end` of a cluster.
- **No symbol by design:** signal names (in `signal`, `resignal`, `exit`,
  handlers and `signals` lists), `tagcase` tags, field names in constructors
  and in selector types, operation names in `has` clauses, and directive names.
- **Handled through the operation instead:** selectors (`x.f`) and the
  operations of selector and routine types (`record[a: int]$get_a`), which
  have an `OpRef` but no routine symbol.

### 4.11 Completion

Text that is being typed, such as `x.` or `int$`, does not parse to anything
useful. So for completion the server analyzes the text again with a marker, an
identifier, inserted at the cursor, right after the part of the word that is
already typed: `x.marker` and `int$marker` parse, and so does nearly every
other unfinished line, thanks to the recovery of the parser. The analysis uses
the settings and library units of the document and is not kept. Where the
marker ends up in the tree tells what to propose:

| The marker is | Proposals |
|---|---|
| the operation in `T$▮` | the operations of `T`: of its cluster (only the exported ones outside the cluster), of record, struct, oneof and variant types, of routine types, and those a `where` clause requires of a type parameter |
| the selector in `x.▮` | the fields: of record and struct types, and the `f` of every operation `get_f` of a cluster or a type parameter |
| a field in `T${▮` | the fields of the record type |
| a tag in `tag ▮` | the tags of the type of the `tagcase` subject |
| a name in an expression or type | the visible names (below) and the reserved words that fit: statement words at the start of a statement, module words outside routines, expression and type words everywhere |
| a new name (declaration, module, equate, field, signal, handler) | nothing |

If the marker is not in the tree, because the parser dropped the text around
it, the visible names and all reserved words are proposed. In comments,
strings and character literals there are no proposals.

**Visible names** (`Scopes`) are collected along the path from the place out to
the unit: the declarations of the enclosing bodies that come before the place
(a variable is not visible in its own initialization, but in the handlers of
`x: t := e except when ...`), `for` variables, handler, `tagcase` and `others`
variables, `own` variables, equates and `rep`, the parameters of the routine and
the cluster, the operations of the cluster, then the routines, clusters and
equates of all units of the program, then those of the bundled library. An inner
name hides an outer one, as in the checker.

Each proposal carries the declaration or heading as `detail` (as in hover) and
the comment lines above the declaration as documentation. `sortText` lists
nearer names first: local, cluster, program, library, reserved words. The
client filters by what has been typed; the server sends everything that fits
the place. `$` and `.` start completion.

### 4.12 Signature help

The open parenthesis of the call is found in the tokens: from the cursor back
over balanced brackets, counting the commas at the outermost level. Parentheses
that only group an expression are passed over. Reserved words that cannot be in
an argument list (`then`, `do`, `end`, `:=` and others) end the search without
an answer. The call is then looked up in the tree by the end of its target. If
it is missing or does not resolve, as with a call that is not finished and runs
into the next lines, it is looked up in the text with a marker and a closing
parenthesis inserted at the cursor.

The label is the routine as the checker resolved it, with parameter names from
its heading and the actual types (`array[int]$addh(a: array[int], elt: int)`),
followed by `returns`, `yields` and `signals`. Routine values (`proctype`
variables) show the types only. `(` and `,` start the help, `)` updates it.

**Measured:** on the largest golden solution (483 lines), completion takes
7 to 16 ms and signature help under 4 ms once the JVM is warm; the first
request after the start takes about 200 ms.

### 4.13 Rename

`textDocument/prepareRename` answers the range and spelling of the name under
the cursor, or an error whose message the client shows; `textDocument/rename`
answers a workspace edit.

**What can be renamed:** variables, arguments, `own` variables, parameters of
routines and clusters, equates, routines, clusters and operations. The edit
covers every use that find references knows, in every unit of the program
(library units, `.spc` and `.clu` of a module, include files), and the name
after the closing `end`. A top-level routine or cluster of a library unit, or
an operation of such a cluster, is also renamed in the other programs of the
workspace folder that have the library unit among their units; files that do
not contain the name are passed over without analysis.

**Fields and tags** of a selector type are renamed with every occurrence that
section 4.9 finds: the name in the type, `x.a`, `x.a := v`, `T${a: v}`, the
part after the prefix of `get_a`, `set_a`, `replace_a`, `make_a`, `is_a`,
`value_a` and `change_a`, and `tag a`. The type must be written exactly once in
the program, typically in an equate such as `rep = record[...]`; two spellings
of the same structure are the same type in CLU, and renaming both would
surprise, so that is refused with both places named. A type that is written
only in the bundled library is refused too. If the one spelling is in a library
unit, the other programs of the folder that use it are renamed as well. A
duplicate field, a library routine that needs the old field, or a `where`
clause that asks for `get_a` are left to the check.

**Exits:** `exit e` and the when arm that catches it, from either place, with
every other `exit` that the arm catches. Refused: an arm that also catches an
exception of a routine or of a procedure value, and `failure` as the old or the
new name.

**What is refused, with a message:**
- exceptions that routines signal: the names in a `signals` list, `signal`,
  `resignal`, and when arms that catch them;
- names without a symbol that are no field, tag or exit, such as the operations
  of `has` clauses;
- the bundled library, `rep`, and `start_up` (a program starts there);
- operations that are used through an operator or selector anywhere (`a + b`,
  `x.f`, `x.f := v`, `a[i]`): the new name would break the sugar. The message
  names the first such use;
- a new name that is not a name, a reserved word, `start_up` or `rep`.

The new name is written as given; names are compared without case, as the
lexer does.

**The check:** instead of rules about hiding, every affected program is
analyzed again with the renamed texts (`Workspace.analyzeVariant` and
`analyzeFile` take texts in place of files). Before and after, the server
records which declaration every name denotes, which operation every operator
or other sugar stands for, which field every field or tag name denotes (its
type, given by the place it is written, and its name), where the exceptions
and exits come from that every when arm and resignal statement catches, and
the diagnostics, with the message text renamed.
The places of the old analysis are moved by the length difference of the
renamed occurrences before them. If anything differs, nothing is renamed and
the error names the first difference, such as "after the rename, the name at
main.clu:12:5 would refer to the declaration at main.clu:3:5". The check also
catches indirect breaks, such as an operation that a `where` clause elsewhere
needs by its name.

**Measured:** on the largest golden solution, a rename takes 10 to 18 ms once
the JVM is warm; renaming a field there takes 5 to 16 ms, an exit in the
largest program that has one about 2 ms.

### 4.14 Semantic tokens

`textDocument/semanticTokens/full` and `.../range` give a token for every name
of the document. Reserved words (including the built-in type names such as
`int`), literals and comments are left to the grammar.

| CLU | Token type | Modifiers |
|---|---|---|
| clusters, `rep` | `type` | `defaultLibrary` for the bundled library |
| type parameters | `typeParameter` | |
| value parameters of routines and clusters | `parameter` | `readonly` |
| procedures and iterators | `function` | `defaultLibrary` |
| operations | `method` | `defaultLibrary` |
| arguments | `parameter` | |
| local variables | `variable` | |
| `own` variables | `variable` | `static` |
| equates | `variable` | `readonly` |
| fields: selectors, record constructors, `record` and `struct` types | `property` | |
| tags: `tagcase` arms, `oneof` and `variant` types | `enumMember` | |
| exception names: `signals`, `signal`, `except when`, `resignal`, `exit` | `event` | |

Every declaring name also has `declaration`, and every target of an assignment
or `for` has `modification`. Names with a symbol take their type from the
symbol; names without one from the node they stand in. Names that do not
resolve get no token and keep the color of the grammar. The extension maps
`event`, `enumMember` and `variable.static` to TextMate scopes, so that themes
without rules for semantic tokens still color them.

**Measured:** on the largest golden solution, the tokens take under 1 ms; the
request including a new analysis of a changed document 6 to 10 ms.

### 4.15 Formatting

`textDocument/formatting` and `.../rangeFormatting` indent the text in the
layout of the CLU programs on Rosetta Code. The formatter is the package
`org.clu.format`, which uses only the lexer and the parser; `clu --format`
runs the same code.

**Only the indentation changes.** Line breaks and the spacing inside a line
stay as the author wrote them. Authors of CLU programs align arguments,
`when` arms and continued expressions by hand, and often put two short
statements on one line; a formatter that set the text anew would undo that,
and it would have to place every comment again. White space between tokens
has no meaning in CLU and no token spans a line, so re-indenting cannot change
the program. Besides the indent, white space at the end of lines is removed,
tabs at the start of a line become spaces, and the text ends with exactly one
line end. Each line keeps its own line end.

**The indent of a line** follows from its first token and the syntax tree,
line by line from the top, so that the new indent of every earlier line is
known. `w` is the indent width:

| first token of the line | indent |
|---|---|
| a definition, equate or directive at the top level | 0 |
| an element of a body: statement, declaration, equate, `own`; an operation of a cluster | the line of the opener + `w` |
| `end` | the line of the opener |
| `elseif`, `else` | the line of the `if`; the column of `then` if `then` starts a line |
| `tag`, `others` of a `tagcase` | the `tagcase` line + `w` |
| `except`, `resignal` | the line where the protected statement starts; if it was deeper than that line, at its old distance from it |
| `when`, `others` of an `except` | the column of the first `when` if it is on the `except` line, else the `except` line + `w` |
| `end` of an `except` | the `except` line; the column of the first `when` on the `except` line if it was there |
| any other token: a continuation line | its old distance to the line where its statement or heading starts; one level deeper than that line if it was not indented at least as far |

The opener is the first token of the construct: the name of a routine or
cluster, `if`, `elseif`, `else`, `for`, `while`, `begin`, `tagcase`, `tag`,
`when` or `others`, and for the `end` of an except statement the `except`.
An opener in the middle of a line counts too: after
`n: int := f(s) except when bad:` the handler body is one level deeper than
that line, and its `end` is aligned with it. If the first element of a body
follows its opener on the same line (`when bad: stmt`), the other elements
of the body are aligned with it. The body of an except arm is one level
right of its `when` if the arms are aligned under a first `when` on the
`except` line, or if the author indented the body right of the `when`.

A comment line takes the indent of the next line of code, or the indent of a
body if that line is an `end`; a comment line that starts in the first
column stays there, since commented-out code and markers often do. A line
whose leading white space holds a form feed or vertical tab is left alone.

**Two layouts of `except`.** In the Rosetta Code programs, 29 of 31
`except` lines of their own are at the indent of the protected statement,
and the `end` is aligned with the `except` line. The Reference Manual, the
PCLU library, the book and the solutions in the test data indent `except`
deeper than the statement, the bodies right of the `when`, and put the `end`
under the first `when`. The formatter keeps the layout it finds: a deeper
`except` keeps its distance to the statement, and an `end` under the first
`when` stays there. Only an `except` that is not deeper is put at the
indent of the statement.

**Text with syntax errors is not formatted.** The tree of a broken text may
not reflect what the author meant, and while a line is half typed the
formatter would move the lines after it. The server answers no edits and
shows a warning; semantic errors do not matter. Integer literals are read as
64 bits, so that a literal of a 64-bit program is no error.

**Range formatting** formats the whole text and answers only the edits of
lines in the range, so that the indent always follows from the lines above.
The width is `tabSize` from the request; the extension fixes it to 4 for CLU.
Every changed line is one edit, which leaves the line end alone. Documents
of the bundled library are read-only and get no edits.

**Measured:** formatting the 1,640 CLU sources of the test data and the book
takes under 10 s in all, including the checks of the corpus test. It
re-indents 14 lines of the 252 Rosetta Code programs and 17 lines of the 166
book examples, most of them handler bodies that were not exactly one level
right of their `when`.

### 4.16 Call hierarchy

`textDocument/prepareCallHierarchy`, `callHierarchy/incomingCalls` and
`callHierarchy/outgoingCalls` (VS Code: Show Call Hierarchy, Shift+Alt+H).

**Prepare** gives the routine at the cursor: its name in the heading, a call,
`t$op`, or an operator or selector that stands for an operation of a cluster.
Elsewhere inside a routine, it gives that routine. Outside routines it gives
nothing.

**What counts as a call:** every use of the routine that the checker resolved,
the same uses that find references lists (section 4.9), without the name after
`end` and without the name in the operation list of a cluster. A routine
passed as a value (`sort(a, less)`) counts too: it is the place where the
routine enters, and one would miss it otherwise. Calls through procedure
variables and parameters, and through the operations of type parameters
(`t$lt` with `where t has lt`), have no known routine and are not shown.

**Incoming calls** come from every unit of the program, grouped by the routine
they are in. A use in an equate or `own` declaration of a cluster is a call from
the cluster; one in an equate outside clusters is a call from the equate, such
as a table of routines. If the routine is declared in a library unit of the
workspace folder, the other programs of the folder that use the unit are
searched as well, as for rename (section 4.13).

**Outgoing calls** are the calls in the routine's body, in the order of their
first call. Operations and procedures of the built-in types (`builtin.spc`:
`int`, `string`, `array`, `stream` and so on) are left out; otherwise every
`+` and every `stream$putl` would bury the calls that matter. Routines of the
bundled library modules written in CLU, such as `trim_both`, are shown.

**Items** carry the place of their declaration and the document the hierarchy
was asked for. The follow-up requests find the routine there again, so they
also work for items in files that are not open, and answer nothing if the
routine is gone.

**Measured** over the 4,442 routines of the golden sources: a request takes
0.16 ms in the median and 0.7 ms at the 99th percentile. Searching the other
programs of a folder costs an analysis of each, as for rename.

### 4.17 Folding, selection ranges, document links, workspace symbols

Four small features that only read. The first three use only the syntax tree
and the tokens of the document, so they work while the program has errors.

**Folding** (`textDocument/foldingRange`) keeps the closing `end` visible:
- a routine, cluster, `for`, `while` or `begin` folds from its first line to
  the line before its `end`;
- an `if`, `tagcase` or `except` folds arm by arm, so the lines with
  `elseif`, `else`, `tag`, `others` and `when` stay visible; each arm folds up
  to the line before the next arm or the `end`;
- equates and `own` declarations of more than one line fold as a whole, such
  as a table of routines;
- two or more consecutive lines that hold only a comment fold as a comment
  block.

A range that would hide no line is left out. Of two ranges on the same first
line, the longer stays, since the client keeps only one.

**Selection ranges** (`textDocument/selectionRange`, Shift+Alt+Right) grow
from the innermost node at the cursor (`NodeFinder`) out through the enclosing
nodes to the whole document. Inside a comment, the comment is the first step.
Nodes with the same range count once, so each step selects more.

**Document links** (`textDocument/documentLink`): the file name of each
`# include "file"` links to the file, found as the compiler finds it
(`SourceResolver.includePath`: the directory of the including file, `.equ`
added to a name without a suffix). A file that does not exist gets no link;
the include already has a diagnostic. The library units of the program are
named in the settings, not in the CLU text, so they have no links.

**Workspace symbols** (`workspace/symbol`, Ctrl+T) search by name:
- the files: the `.clu`, `.spc` and `.equ` files under the workspace folders
  (hidden directories, `target` and `node_modules` are skipped), the library
  units of `clu.libraries`, also outside the folders, and the open documents
  with the text in the editor; not the bundled library, which go to definition
  reaches;
- the symbols: top-level routines, clusters and equates, and the operations of
  clusters with the cluster as container;
- the order: names that start with the query, then names that contain it, then
  names that contain its characters in order (`sqre` finds `square`); at most
  500.

Each file is only parsed, not analyzed, and only its symbols are kept, by the
file's modification time and size or the document's version. Keeping the
syntax trees of a large folder would cost too much memory.

**Measured:** folding takes 0.06 ms in the median over the 1,640 sources of
the test data and the book examples. A workspace symbol search over this
repository (about 1,900 CLU files) takes 1.6 s the first time and about 0.1 s
after that, mostly for walking the folder.

### 4.18 Linked editing

`textDocument/linkedEditingRange`: while the name of a routine or cluster is
typed in its heading or after `end`, the other places change with it. For an
operation of a cluster, its entry in the cluster's `is` list changes too. Only
places spelled exactly as the heading count, and there must be at least two.
The word pattern is a CLU name, so typing a blank or a bracket ends linked
editing. The answer comes from the syntax tree alone.

VS Code asks for linked editing only with `editor.linkedEditing` on; the
extension turns it on for CLU files (section 3.1). Rename (`F2`) does the same
in one step and also changes the uses.

## 5. History

Editor support was built in this order:

1. The extension: grammar with tests, editing rules, snippets, run command,
   packaging.
2. The server core: `Json`, `Transport`, `Server`, `Documents`, `LineMap`,
   `clu --lsp`, programs with `clu.libraries`, diagnostics; the client starts
   the server; the robustness test.
3. Navigation: `Walker` and `NodeFinder`, outline, hover, definition with
   library documents, references and highlighting; the gaps in the symbol
   table closed (extension version 0.1.0).
4. Completion and signature help, with the marker analysis, the visible names
   and a corpus test of both (0.2.0).
5. Rename with the check of the meaning, semantic tokens, and corpus tests of
   both (0.3.0).
6. Formatting of documents and ranges, and `clu --format`; references and
   highlighting of fields, tags and exception names; rename of fields and tags
   of a type written once, and of exits; the call hierarchy; folding and
   selection ranges, document links and workspace symbols; go to type
   definition and linked editing (0.6.0).

## 6. Tests

**Unit tests:**
- `Json`: round trips, escapes, numbers, malformed input.
- `Transport`: partial and combined reads, extra headers, UTF-8 bodies.
- `LineMap`: `\n`, `\r\n`, a lone `\r`, an empty last line, positions past the end.

**Protocol tests:** a test session runs the server in the same JVM on piped
streams, sends requests and waits for answers and notifications. The features
are tested on small CLU texts in which a marker gives the cursor position.

**Corpus tests** over every golden source (corpus, solutions, programs of
several units with their `lib/` directories):
- the diagnostics equal those of `clu --check`, that is, none;
- the outline lists every definition;
- hover at every name and every operator answers, and is not empty where there is a symbol;
- definition of every name lands on a name with the same spelling (ignoring case);
- references of every declaration contain all uses that the symbol table knows;
- references at every field, tag and exception name (about 10,000) contain the
  name itself; a field or tag finds a field name in a type, and a when arm name
  other than `failure` finds more than itself. The 12 misses are by design: an
  exception of a `has` operation or of an operation of a selector type, which
  has no heading, and the tags of a oneof that is written only with a type
  parameter. The test requires 99 %;
- completion and signature help (`CompletionCorpusTest`) on a sample of about
  5,000 places: from the start of a name, or of an argument of a call, the rest
  of the line is deleted, as if it were about to be typed. Completion must
  propose the name that the source has there (operations after `$`, fields
  after `.`, names in expressions and types), and signature help must name the
  routine and the argument. All places pass; the test requires 99 %.
- rename (`RenameCorpusTest`): every sixth declaration of the main units of
  the cases that run fast (about 1,000 renames in 440 programs) is renamed to a
  fresh name. The rename must succeed, unless the symbol cannot be renamed by
  design, and the renamed program must print the same as the original when the
  interpreter runs it, which checks the check of the server independently. A
  third of them are also renamed to the name of another symbol of the unit:
  then the rename must be refused or the program must print the same. All pass;
  about 330 of the clashes are refused. In the same way, every third field or
  tag name in a type is renamed (about 50), a third of them also to another
  field of the same type, which must be refused, and every when arm that
  catches only exits (16). One field rename is refused by the check: a tagcase
  over a `oneof` written with a type parameter, whose tags section 4.9 does not
  find.
- semantic tokens (`SemanticTokensCorpusTest`): every name with a symbol has
  exactly one token of the type its symbol asks for, the tokens are in order and
  do not overlap, and the answer of the server encodes the same list. Of the
  162,654 names, only the two directive names have no token.
- call hierarchy (`CallHierarchyCorpusTest`): for each of the 4,442 routines of
  the main units, prepare at its name gives it; its incoming calls are exactly
  its references without the declaration, the name after `end` and the name in
  the operation list; and each of its outgoing calls (about 6,200) appears as an
  incoming call of the callee from it, with the same ranges.
- folding and selection ranges (`RangesCorpusTest`) over every CLU source of
  the test data and the book examples, broken ones included, 1,640 files with
  about 18,000 folding ranges: the ranges lie in the text, are sorted, have
  distinct first lines and nest without partial overlap, and each of the
  about 7,000 routines of three lines or more folds from its first line. At
  40 places in each file (about 69,000), the selection chain starts at the
  place, each step holds the one before and is larger, and the last is the
  whole document. At the heading name of each of the about 7,300 routines
  and clusters with an `end` name, linked editing covers both names, all
  spelled the same.
- type definition (`NavigationCorpusTest`) at each of the about 20,000
  declared variables of the golden sources whose type is a cluster, a selector
  type, a type parameter or `cvt`: there is an answer, every location is a
  name, and for a cluster type without parameters the first is the cluster.

- formatting (`FormatCorpusTest`, in `org.clu.format`) over every CLU source
  of the test data and the book examples, 1,640 files: the tokens are the
  same before and after (comments without trailing white space), formatting
  again changes nothing, the result has no syntax errors, and every `end` at
  the start of a line is aligned with the line of its opener (or, for an
  except statement, with a first `when` on the `except` line), checked on the
  syntax tree independently of the formatter. 17 sources are not formatted
  because they have syntax errors on purpose: tests of rejected programs,
  corpus programs that the reference compiler rejects, and book examples of
  errors.
  `FormatterTest` has a small text for each rule.

**Robustness test** on a fixed sample of 40 sources, with a fixed seed:
- every source is cut at 20 points;
- every tenth line is deleted;
- random characters are deleted or inserted.

After each edit the server analyzes the text and answers outline, hover,
definition, type definition and linked editing at several positions, prepare
call hierarchy with incoming and outgoing calls and selection ranges there,
semantic tokens, formatting, folding ranges and document links once, and
completion, signature help, prepare rename and rename at some of them; rename
may refuse, but only with a message. Formatting may answer no edits; if it
answers some, the formatted text must have the same tokens. Nothing may throw,
every range must lie in the text, and each analysis must take under one
second. The test also counts diagnostics per syntax error (section 4.5). All
this takes well under a minute.

**Front end independence:** a test reads the imports of `org.clu.lsp` and
rejects `org.clu.interp`, `ir`, `jvm` and `rt`.

**Measured:** the corpus test (1052 cases) takes about 2 s, the navigation
test over all 162,654 names about 10 s, and the robustness test about 1 s for
its 1000 analyses. Once the library is loaded, the slowest analysis takes
3 ms.

**The extension:**
- `npm test` runs the unit tests of the client (the parsing of `java -version`;
  with `CLU_TEST_JAVA` set to a java executable also a real run) and the
  grammar tests.
- A checklist for the installed extension, worked through by hand in VS Code
  after a change to the extension or the server. The key bindings are those
  of VS Code on Windows.

**Checklist for the installed extension:**

*Basics*
- Highlighting: open a few solutions and a book example; keywords, strings,
  comments and type names are colored, also with semantic highlighting off.
- Indentation: typing Enter after `proc ... =`, `do`, `then` or `tag ... :`
  indents one level; typing `end`, `else` or `elseif` moves the line back.
- Run command: run a program of one file, then a program with library units
  in `clu.libraries`; the output appears in the terminal.
- Diagnostics while typing: a syntax error and a type error are marked within
  a moment and disappear when fixed.
- A wrong `clu.java` setting gives a readable error; setting it back and
  running CLU: Restart Language Server makes everything work again.

*Navigation*
- Outline (Ctrl+Shift+O) lists the routines, clusters with their operations,
  and equates.
- Hover over a variable, a call, `t$op` and an operator shows type and
  signature.
- `F12` on a name of the program goes to its declaration; on `int$add` or
  `array[int]` it opens the bundled library (`clu-library:`).
- Go to Type Definition (context menu) on a variable `p: point` goes to the
  cluster `point`; on a variable of type `rep` or an argument `cvt` it goes
  to the `rep` equate; on a routine it gives nothing.
- Find all references (Shift+F12) on a variable, a routine, a field name in
  `r.f` and an exception name in `when`; the occurrences are highlighted when
  the cursor stands on a name.
- Ctrl+T finds routines and clusters of other files of the folder by part of
  the name (`sqre` finds `square`).
- Ctrl+click on the file name of `# include "file"` opens the file.
- Show Call Hierarchy (Shift+Alt+H) on a routine: incoming calls, and
  outgoing calls without the operations of the built-in types.

*Editing*
- Completion (Ctrl+Space) after `$`, after `.` and in an expression; signature
  help (Ctrl+Shift+Space) inside the arguments of a call, with the current
  argument marked.
- Rename (`F2`) of a variable, a routine of a library unit (also changed in
  the programs that use it), a field of a `rep = record[...]` (with the
  `get_` and `set_` forms) and an exit with its when arm. Renaming a variable
  to the name of another variable of the same routine is refused with a
  message, and so is renaming an exception that a routine signals.
- Linked editing: typing in the name of a routine heading changes the name
  after `end` at the same time; for an operation also its entry in the `is`
  list. A blank or a bracket ends it.
- Format Document (Shift+Alt+F) and Format Selection (Ctrl+K Ctrl+F) on a
  badly indented program fix the indentation and leave everything else; a
  deeper `except` stays where it is.

*Display*
- Folding: routines, loops, `if` arms, `tagcase` arms and comment blocks fold;
  the closing `end` stays visible (Ctrl+Shift+[ and Ctrl+Shift+]).
- Expand selection (Shift+Alt+Right) grows step by step from a name to its
  expression, statement, routine and the whole file; Shift+Alt+Left shrinks it.

*Debugger* (`docs/debugger.md`)
- F5 in a CLU file without a `launch.json` debugs it; a breakpoint on an empty
  line moves to the next statement; the program stops there.
- Step Over, Step Into and Step Out in a program with a user iterator: over the
  end of a loop body goes to its next pass; the call stack shows the body, the
  iterator at its `yield` and the routine at its `for`.
- The Variables view shows a record, an array (expandable by index), a oneof
  and a cluster object with its `rep`; hovering a variable shows its value.
- A watch `a[i] + 1` and an invocation of a routine of the program in the Debug
  Console show their values; an error shows its message.
- A breakpoint with the condition `i = 3` in a loop stops once; one with the
  hit count `%2` stops at every second pass; a logpoint `i is {i}` writes to
  the Debug Console and does not stop; a condition with an error is shown as
  unverified, with the message.
- In a generic routine paused in the instance for `int`, a watch `x + 1`
  shows its value even if the `where` clause does not require `add`.
- A function breakpoint `sort` (*+* in the Breakpoints view) stops at the
  first statement of `sort` in every instance, `sort[int]` only in that one;
  `nothing` stays unverified, with a message.
- Typing `p.` or `int$` in the Debug Console while the program is paused
  proposes the fields of `p` or the operations of `int`; an empty line
  proposes the variables visible at the statement.
- *Set Value* on an integer variable and on an array element changes the
  value, and the program goes on with it.
- A program that fails stops where the failure arises, with the failure text;
  with the filter off it runs to its end.
- Pause stops an endless loop; the stop button ends it.
- With `"console": "integratedTerminal"` the program reads a line typed in the
  terminal; stop during the read ends the program.
- CLU: Debug File in the editor title debugs the active file.

## 7. Not built yet

- Renaming exception names that routines signal, and fields of a type that is
  written in more than one place.
- Incremental analysis, if measurements ask for it.
