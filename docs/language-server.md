# CLU in VS Code: extension and language server

This document plans editor support for CLU in two steps:

1. A VS Code extension with syntax highlighting, editing rules, snippets and a
   command that runs the current file.
2. A language server in Java that the extension starts. Its first version
   reports problems while the user types, and offers an outline, hover, go to
   definition, find references and highlighting.

Completion and signature help followed as milestone L4 (sections 4.11 and
4.12), rename and semantic tokens as L5 (sections 4.13 and 4.14). Formatting
is a later step, and so is the debugger (M10 of `bytecode-backend.md`).

**State:** steps 1 and 2, completion, rename and semantic tokens are done
(milestones L1 to L5, section 5). The sections below describe what was built; where the plan left a
decision open, the decision and its numbers are given.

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
  server/                        generated: clu-jvm.jar for the .vsix (not in Git)
scripts/package_vscode.sh        build the jar, copy it, build the .vsix
src/main/java/org/clu/lsp/       the server
src/test/java/org/clu/lsp/       its tests
```

`vscode/node_modules/`, `vscode/server/` and `*.vsix` go into `.gitignore`.

**Client dependencies:** `vscode-languageclient` (runtime). **Development dependencies:** `@vscode/vsce` (packaging)
and `vscode-tmgrammar-test` (grammar tests). The server has no
dependencies besides JUnit for its tests.

## 3. Step 1: the extension without a server

### 3.1 Manifest

- Language id `clu`, alias `CLU`, file extensions `.clu`, `.spc` and `.equ`.
- Extension name `clu`, display name `CLU`, publisher `clu-jvm`. Version `0.3.0` (0.1.0 for L1 to L3, 0.2.0 for L4).
- `engines.vscode` at the version that `vscode-languageclient` 10 needs.
- **Defaults for CLU files** (`configurationDefaults`):
  - `files.encoding: iso88591`. CLU characters are 8 bits wide, and the
    front end reads files as ISO-8859-1. In UTF-8, a byte above 127 would
    otherwise turn into a different character in the editor.
  - `editor.insertSpaces: true`, `editor.tabSize: 4`.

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
- Folding uses the indentation, which this layout makes reliable.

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
   `vscode/clu-0.3.0.vsix`, about 1 MB.

The extension is installed with `code --install-extension vscode/clu-0.3.0.vsix`.
The packaging step lives in `vscode/package.json` rather than in `scripts/`,
which is not part of the repository.

## 4. Step 2: the language server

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
- **Capabilities of the first version:**
  - full text synchronization;
  - `publishDiagnostics`;
  - `documentSymbol` (hierarchical);
  - `hover`, `definition`, `references`, `documentHighlight`;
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
| `Completion`, `Scopes`, `Signatures` | completion, the names visible at a place, signature help (L4) |
| `Rename`, `SemanticTokens` | rename with its check, semantic tokens (L5) |
| `ClientIo` | URIs to paths and back, library documents |

`org.clu.ast` gets a `Walker` that lists the children of every node of the
sealed hierarchies, and a `NodeFinder` that returns the path from the unit to
the innermost node at an offset. Hover and navigation need them now; completion
and the debugger will need them later.

### 4.3 Documents and positions

- **Full text sync:** the largest solution has under 500 lines, so incremental sync is not worth
  it now.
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

**One expansion for CLI and server.** The expansion of `--lib` and the choice of
roles moved from `org.clu.cli` into the front end (`org.clu.sema.LibraryFiles`),
so that the command line and the server cannot treat the same list of files
differently.

**Compiled units** in `clu.libraries` (a directory of compiled units or a jar)
have no source text to check against; the server skips them with one error at
the top of the file. The run command passes them on to `clu`.

**When to analyze again:**
- A change in F analyzes F's program again.
- A change in a library unit analyzes again every open file whose program
  contains that unit.
- Parse results of library units are cached by path and text.
- The whole set is checked again each time, which is the simple form. The
  incremental scheme of `separate-compilation.md` (section 9) comes only if
  measurements ask for it. Today `clu --check` of the largest solution takes
  about 270 ms including JVM start and loading the library; a warm analysis
  should take a few milliseconds. The target is under 50 ms for the largest program.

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

### 4.9 References and highlighting

- **`references`:** every name in the units of the program whose symbol is the
  same object, every `t$op` and every operator that the checker resolved to that
  routine. The declaration is included if the client asks for it.
- **`documentHighlight`:** the same, in the current document. Declarations and
  assignment targets are marked `Write`, everything else `Read`.
- **Uses in the library:** for library routines, only uses in the units of the
  program are listed, not uses inside the library.

### 4.10 Gaps in the symbol table

Hover, definition and references rely on `Analysis.symbol(Name)` and
`Analysis.denotation(Expr)`. `NavigationCorpusTest` lists every `Name` of the
golden sources that has no symbol, grouped by syntactic position. Of 162,654
names, 21,103 had none at first. 10,628 of them are recorded now, and the other
10,475 have none by design or are handled through their operation:

- **Recorded now:** `array` and `sequence` in types, which go to the
  specification clusters `array_` and `sequence_`; `rep` in types, which goes
  to the `rep` equate of the cluster; and the name after the final `end` of a
  cluster.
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

**What is refused, with a message:**
- names without a symbol: fields, tags, exception names;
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
or other sugar stands for, and the diagnostics, with the message text renamed.
The places of the old analysis are moved by the length difference of the
renamed occurrences before them. If anything differs, nothing is renamed and
the error names the first difference, such as "after the rename, the name at
main.clu:12:5 would refer to the declaration at main.clu:3:5". The check also
catches indirect breaks, such as an operation that a `where` clause elsewhere
needs by its name.

**Measured:** on the largest golden solution, a rename takes 10 to 18 ms once
the JVM is warm.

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

## 5. Milestones

L1 to L3 were built in one go and committed together; L4 and L5 followed. The
checklist for the installed extension (section 6) is worked through by hand in
VS Code.

| Milestone | Content |
|---|---|
| L1 | Step 1: extension, grammar with tests, editing rules, snippets, run command, packaging |
| L2 | Server core: `Json`, `Transport`, `Server`, `Documents`, `LineMap`, `clu --lsp`, programs with `clu.libraries`, diagnostics; the client starts the server; robustness test |
| L3 | Navigation: `Walker`/`NodeFinder`, outline, hover, definition with library documents, references and highlighting; gaps in the symbol table closed |
| L4 | Completion and signature help, with the marker analysis, the visible names and a corpus test of both |
| L5 | Rename with the check of the meaning, semantic tokens, and corpus tests of both |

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
  about 330 of the clashes are refused.
- semantic tokens (`SemanticTokensCorpusTest`): every name with a symbol has
  exactly one token of the type its symbol asks for, the tokens are in order and
  do not overlap, and the answer of the server encodes the same list. Of the
  162,654 names, only the two directive names have no token.

**Robustness test** on a fixed sample of 40 sources, with a fixed seed:
- every source is cut at 20 points;
- every tenth line is deleted;
- random characters are deleted or inserted.

After each edit the server analyzes the text and answers outline, hover and
definition at several positions, semantic tokens once, and completion,
signature help, prepare rename and rename at some of them; rename may refuse,
but only with a message. It must not throw, every range must lie in
the text, and each analysis must take under one second. The test also counts
diagnostics per syntax error (section 4.5). All this takes well under a minute.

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
- A written checklist for the installed extension: highlighting of a few
  solutions, indentation while typing, the run command with and without
  `clu.libraries`, diagnostics while typing, outline, hover, `F12` into the
  library, references, a server restart, and a wrong `clu.java` setting with a
  readable error.

## 7. Documentation

- `vscode/README.md`: features, settings, requirements (JDK 25), installation.
- The `README.md` of the repository gets a section "Editor support".
- `separate-compilation.md` section 9 and the M10 row of
  `bytecode-backend.md` point to this document.

## 8. Later (step 3 and beyond)

- Formatting in the project layout.
- Renaming fields, tags and exception names, which have no symbol.
- Incremental analysis, if measurements ask for it.
- The debugger (DAP), which reuses the client, `NodeFinder` and the library documents.
