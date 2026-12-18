# CLU for VS Code

Editor support for [CLU](https://en.wikipedia.org/wiki/CLU_(programming_language)), the
language of Barbara Liskov's group at MIT, as implemented by CLU-jvm (`.clu` programs and
library units, `.spc` interfaces and `.equ` equate files).

- **Highlighting** from a TextMate grammar: reserved words in any case, built-in and
  library types, operations in `type$operation`, definitions, signal names (after `signal`,
  `resignal`, `exit` and `when`, and in `signals (...)`), strings and characters with their
  escapes, numbers, comments and the directives `# include`, `# extend` and `# normal`.
- **Problems while you type**, from the CLU language server: the errors and warnings of
  `clu --check`, with the same wording. A semantic error on a line that has a syntax error
  is left out, since it is nearly always caused by the broken text. A library unit with
  errors is named at the top of the file that uses it.
- **Outline** (the Outline view, breadcrumbs, *Go to Symbol* `Ctrl+Shift+O`): clusters with
  their operations, `rep` and `own` variables, procedures, iterators and equates.
- **Hover**: the declaration of a variable or parameter, the heading of a routine or
  cluster with the comment lines above it, the operation behind an operator, a selection
  `x.f`, an element `a[i]` or a sugared assignment, as the checker resolved it
  (`array[int]$addh: proctype (array[int], int)`), and the type of any other expression.
- **Go to definition** (`F12`, `Ctrl`+click): variables, parameters, equates, routines,
  clusters and operations, also behind operators, across the library units of the
  program, and into the bundled library, whose modules open as read-only documents.
- **Completion** (`Ctrl+Space`, and after `$` and `.`): the operations of a type after
  `type$` (`int$`, `array[int]$`, a cluster of the program, a record type, a type parameter
  with its `where` clause), the fields after `value.`, the fields in `T${...}` and the tags
  in a `tagcase`, and elsewhere the variables, parameters, routines, clusters and equates
  visible at the cursor, nearest first, and the reserved words that fit there. Each
  proposal shows its declaration and the comment above it. It works on lines that are not
  finished yet.
- **Signature help** in calls (after `(` and `,`): the heading of the routine with the
  actual types, such as `array[int]$addh(a: array[int], elt: int)`, its exceptions and
  comment, and the argument the cursor is at.
- **Rename** (`F2`): variables, parameters, `own` variables, equates, routines, clusters and
  operations; fields and tags of a type that is written once (such as the `rep` of a cluster);
  an `exit` together with the when arm that catches it. Renames cover all units of the program and in the other programs of the folder that use
  a renamed library routine or cluster. Before anything changes, the renamed program is
  analyzed again; if a name would then denote another declaration (because the new name
  hides or is hidden by another one), an operator another operation, or the problems would
  change, nothing is renamed and a message says why. Exceptions that routines signal, `rep`,
  `start_up`, the bundled library and operations used through operators or selectors
  (`a + b`, `x.f`) cannot be renamed.
- **Semantic highlighting**: names are colored by what they denote: types, type parameters,
  routines, operations, parameters, variables, `own` variables, equates, fields, tags and
  exceptions. Declarations, assignments and names from the bundled library are marked, so a
  theme can set them apart.
- **Formatting** (*Format Document*, `Shift+Alt+F`, and *Format Selection*): indents the
  lines in the layout of the CLU programs on Rosetta Code: four spaces per level, `end`
  aligned with the line that opens the construct, an `except` on its own line at the indent
  of its statement. An `except` that is indented deeper, as in the Reference Manual, keeps
  that layout. Line breaks and the spacing inside lines stay as they are; a line that
  continues a statement keeps its distance to the statement's first line, and a comment in
  the first column stays there. A file with syntax
  errors is left alone, with a message. `clu --format` does the same on the command line.
- **Find references** (`Shift+F12`) and **highlight**: every use of the name under the
  cursor in the units of the program, operators that stand for an operation included;
  declarations and assignments are marked as writes. This also works on fields and tags
  (every use in the same selector type) and on exception names: from a `signals` list to
  the `signal` statements and the handlers of the callers, and from a handler to the
  routines whose exception it catches.
- **Call hierarchy** (*Show Call Hierarchy*, `Shift+Alt+H`): the callers of a routine and the
  routines it calls, also through operators of clusters (`p + q`). A routine passed as a
  value counts as a call. Calls of the built-in types (`int`, `string`, `array`, `stream`
  and so on) are left out of the outgoing calls; calls through procedure variables and type
  parameters have no known target and are not shown.
- **Folding**: routines, clusters, loops and `begin` blocks fold up to their `end`, which stays
  visible; `if`, `tagcase` and `except` fold arm by arm; also equates of several lines and
  blocks of comment lines.
- **Expand Selection** (`Shift+Alt+Right`) and **Shrink Selection** (`Shift+Alt+Left`): the
  selection grows by the syntax, from a name to its expression, statement, routine and file.
- **Links** on the file names of `# include` directives.
- **Go to Type Definition**: from a variable, parameter or expression to the cluster, type
  parameter or `rep` equate of its type; for `array[point]` to `point`.
- **Linked editing**: typing the name of a routine or cluster in its heading or after `end`
  changes the other places too, for an operation also its entry in the cluster's `is` list.
  The extension turns `editor.linkedEditing` on for CLU files.
- **Go to Symbol in Workspace** (`Ctrl+T`): the routines, clusters, operations and equates of
  all CLU files of the workspace and its library units, by name.
- **Editing:** `%` line comments (`Ctrl+/`), bracket matching and auto-closing, indentation
  after `do`, `then`, `else`, `begin`, `tagcase`, definition headings and arms that end with
  `:`; `end`, `else` and `elseif` move back to the line that opens the construct.
- **Snippets:** `start_up`, `proc`, `iter`, `cluster`, `for`, `fore`, `while`, `if`, `ife`,
  `tagcase`, `except`.
- **Run File** (the run button in the editor title, `Ctrl+F5`, or *CLU: Run File*): saves
  the file and runs it with CLU-jvm in a terminal, where the program can also read input.
- **Debugging** (`F5`, or *CLU: Debug File* next to the run button): breakpoints with
  conditions, hit counts and log messages, function breakpoints, Step Over, Step Into and Step Out, Pause, the call
  stack, the variables of each frame in the form of CLU, CLU expressions in watches and the
  Debug Console, changing variables, and stops where a failure arises; see below.
- **CLU: Restart Language Server**; the server also restarts when a CLU setting changes.

Signal names, tags and field names have no declaration to go to.

## Debugging

Without a `launch.json`, `F5` in a CLU file debugs that file. A launch configuration of the type
`clu` can say more:

```json
{
    "type": "clu",
    "request": "launch",
    "name": "Debug CLU file",
    "program": "${file}",
    "args": [],
    "console": "debugConsole",
    "stdin": "input.txt",
    "stopOnEntry": false
}
```

- `console`: `debugConsole` (the default) sends the program's output to the Debug Console and
  takes its input from the file `stdin`, or none; `integratedTerminal` runs the program in a
  terminal, where it can also read input.
- `cwd`: the directory that relative file names refer to; by default that of the program.
- The width of `int` and the library units come from the settings, as for *Run File*;
  `cluOptions`, such as `["--int-bits=64"]`, replaces them.

The debugger runs the program on the interpreter of CLU-jvm, which is several times slower than
*Run File*. It stops only in the program's own code, not in the library written in CLU, whose
frames show up on the call stack. The exception filters in the Breakpoints view stop where a
failure arises (on by default) and at every `signal` statement.

A function breakpoint (*+* in the Breakpoints view) stops at the first statement of a routine
of the program: `sort` or `box$get` in every instance, `sort[int]` or `box[int]$get` only in
that one, written as the call stack shows it.

Watches, the Debug Console, the conditions of breakpoints and *Set Value* take CLU expressions,
checked as if they stood at the statement where the program is paused: they see the variables
visible there, the routine's arguments, own variables and equates, and the program's routines.
Invocations in them run without stopping; an evaluation that runs longer than 10 seconds ends
with an error. Hovering shows names and selections such as `p.x` and `a[i]`. A log message
writes the values of the expressions in braces, as in `i is {i}`. In a generic routine, an
expression is checked for the instance where the program is paused, so it can use every
operation of the actual types: `x + 1` works in `show[int]`. While typing in the Debug
Console, the names visible at the statement, the operations after `type$` and the fields after
`value.` are proposed.

## Requirements

A Java runtime of version 25 or later. The extension comes with `clu-jvm.jar`.

## Installation

The extension is not in the Visual Studio Marketplace. Download the `.vsix` file from a
release of [CLU-jvm](https://github.com/CLU-lang/CLU-jvm/releases) and install it with
*Extensions: Install from VSIX...* in the command palette, or on the command line:

```
code --install-extension clu-0.6.0.vsix
```

The sources of CLU-jvm and of this extension are at
[github.com/CLU-lang/CLU-jvm](https://github.com/CLU-lang/CLU-jvm).

Before it starts the language server or runs a file, the extension runs `java -version`. If
that Java is older than 25, or cannot be run, it says so and offers to open the setting
`clu.java`.

## Settings

| Setting | Default | Meaning |
|---|---|---|
| `clu.java` | empty | the java executable; empty means `JAVA_HOME/bin/java`, or `java` on the PATH |
| `clu.server.jar` | empty | another `clu-jvm.jar`; empty means the one that comes with the extension |
| `clu.intBits` | `32` | the width of `int`, 32 or 64 bits (`--int-bits`) |
| `clu.libraries` | `[]` | library units of the program, as `--lib`: `.clu` and `.spc` files, directories, compiled units; relative to the workspace folder |
| `clu.trace.server` | `off` | traces the protocol messages in the output channel |

The language server checks a file together with the source units of `clu.libraries`;
compiled units in that list are used by *Run File* only. The text of an open file counts,
also when it is a library unit or an include file of another file.

CLU characters are 8 bits wide, so the extension opens CLU files as ISO-8859-1
(`"[clu]": { "files.encoding": "iso88591" }`). A setting of your own takes precedence.
