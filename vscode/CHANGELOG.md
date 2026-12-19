# Changelog

## 1.0.0

- A debugger (F5, or *CLU: Debug File* next to the run button): breakpoints, Step Over, Step
  Into and Step Out, Pause, the call stack with the bodies of `for` loops over iterators,
  variables shown in the form of CLU (arrays, records, oneofs and the `rep` of cluster objects
  can be expanded), and stops where a failure arises or at `signal` statements. The program
  runs on the interpreter of CLU-jvm; its output goes to the Debug Console, or with
  `"console": "integratedTerminal"` to a terminal where it can also read input. Breakpoints
  can have a condition, a hit count or a log message; watches and the Debug Console evaluate
  CLU expressions, which may invoke routines of the program, checked in a generic routine for
  the instance where the program is paused, and the Debug Console proposes the names,
  operations and fields that fit; *Set Value* changes variables, array elements and record
  components. Function breakpoints stop where a routine begins, in every instance (`sort`,
  `box$get`) or in one (`sort[int]`).
- The version of the extension now follows the version of clu-jvm, so it goes from 0.3.0 to 1.0.0.
- Formatting (*Format Document*, `Shift+Alt+F`, and *Format Selection*): the lines are
  indented in the layout of the CLU programs on Rosetta Code, with `end` aligned with the line
  that opens the construct. An `except` indented deeper than its statement, as in the
  Reference Manual, keeps that layout. Line breaks and the spacing inside lines stay as they
  are. A file with syntax errors is left alone, with a message.
- Find references and highlighting of fields and tags (every use in the same selector type)
  and of exception names (the `signals` list, the `signal` statements, the handlers and
  `resignal` statements that get the exception, and an `exit` with its when arm).
- Rename of fields and tags of a selector type that is written once, such as the `rep` of a
  cluster, in the type, `x.f`, constructors, the `get_`, `set_`, `make_` and other operations
  and `tagcase`; and of an `exit` with the when arm that catches it. The check after a rename
  now also compares what every field name denotes and where every caught exception comes from.
- Call hierarchy (*Show Call Hierarchy*, `Shift+Alt+H`): the callers of a routine, also in the
  other programs of the folder for a library unit, and the routines it calls, without the
  operations of the built-in types.
- Folding by the syntax: routines, clusters, loops and `begin` blocks up to their `end`,
  `if`, `tagcase` and `except` arm by arm, equates of several lines and comment blocks.
- Expand and shrink selection by the syntax.
- Links on the file names of `# include` directives.
- Go to Symbol in Workspace (`Ctrl+T`) over all CLU files of the workspace.
- Go to Type Definition: from a variable or expression to the declaration of its type.
- Linked editing of the name of a routine or cluster in its heading and after `end`;
  `editor.linkedEditing` is on by default for CLU files.

## 0.3.0

- Rename (`F2`): variables, parameters, `own` variables, equates, routines, clusters and
  operations, across the library units of the program and the other programs of the folder
  that use a renamed library routine or cluster. The renamed program is analyzed again: if a
  name would then denote another declaration, an operator another operation, or the problems
  would change, nothing is renamed and a message says why.
- Semantic highlighting: names are colored by what they denote (types, type parameters,
  routines, operations, parameters, variables, `own` variables, equates, fields, tags and
  exceptions), and declarations, assignments and names from the bundled library are marked.

## 0.2.0

- Completion: the operations of a type after `type$`, the fields after `value.`, the fields of
  a record constructor and the tags of a `tagcase`, and elsewhere the names that are visible at
  the cursor and the reserved words that fit, each with its declaration and comment.
- Signature help in calls: the heading of the routine with the actual types, and the argument
  at the cursor.

## 0.1.0

- Syntax highlighting, editing rules, snippets and the *Run File* command.
- The CLU language server: problems while typing, outline, hover, go to definition (also
  into the bundled library), find references and highlighting.
- A check of the Java version before the server starts or a file runs.
