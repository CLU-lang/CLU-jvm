# CLU-jvm

An implementation of the CLU programming language on the JVM.

CLU, designed by Barbara Liskov and her students at MIT in the 1970s, was
built around ideas that many later languages took up: abstract data types
whose representation is hidden behind their operations, iterators with
`yield`, generic types and procedures whose type parameters must provide
certain operations, exceptions declared in the heading of a procedure,
procedures with several results, and passing objects by sharing, as Java and
Python do.

The language is the one of the CLU Reference Manual (MIT/LCS/TR-225) as the
Portable CLU compiler (PCLU) accepts it. The behavior of programs is checked
against golden outputs produced by a PCLU build with a 32-bit `int`
(`testdata/`, see `testdata/pclu-notes.md`); with `--int-bits=64`, against
those of a PCLU build with a 64-bit `int`.

The book *Programming in CLU*, an introduction to the language for
programmers who know Java or C#, is in `book/`; its latest release (as PDF)
is on the [releases page of CLU-lang/Hub](https://github.com/CLU-lang/Hub/releases).

## Status

| Part | State |
|---|---|
| Front end | parses and checks the whole corpus; accepts exactly the programs the reference compiler accepts, among the corpus programs and the compile-time test cases |
| Bytecode back end | the default: translates programs to JVM classes; runs every golden case and every conformance test; units can be compiled ahead of time (`--compile`) |
| Interpreter | runs every golden case as well (`--backend=interp`) |
| Editor support | a VS Code extension and a language server; see below |
| Debugger | in VS Code (F5): breakpoints with conditions, hit counts and log messages, steps, the stack, variables that can be changed, CLU expressions in watches and the Debug Console, and stops on failures; it runs the program on the interpreter (`docs/debugger.md`) |

The library covers the built-in types, the PCLU libraries `misc.lib` and
`useful.lib` (string routines, sorting, `heap`, `table`, `maybe`, `time`,
`xref`, bit operations, hashes, hex and octal numbers, math routines), all
operations of `stream`, `pstream` and the `print` operations, `istream` and
the `encode`/`decode` operations, `file_spec`, `# include`, and the system
routines (environment, process, files and links, `unix_cmd`, host
addresses). The routines of the garbage collector interface signal
`not_applicable`, as PCLU's `etc.spc` prescribes for other implementations.

Not implemented are the parts of the PCLU library that only make sense
inside PCLU, such as its low-level types, heap dumps and terminal control
([`docs/README.md`](docs/README.md#library) lists them). No stream is a
terminal: the terminal operations of `stream` behave as for a file.

`# include "name"` brings in the equates of another file: a name without a
directory is looked up next to the including file, and a name without a
suffix gets `.equ`.

## Building

Requires JDK 25 in `JAVA_HOME`. Maven is fetched by the wrapper.

```
./mvnw verify
java -jar target/clu-jvm.jar testdata/golden/100_doors/prog1/src.clu
```

## Command line

```
clu [options] <source.clu> [arguments of the program]
clu [options] <compiled program: a directory or .jar> [arguments of the program]
clu [options] --compile <out> <unit.clu>...
clu [options] --interface <unit.clu>
clu --format [--check] <source.clu>
  --check           check the program and report problems, do not run it
  --print           print the parsed program as CLU source text
  --int-bits=N      width of int: 32 (default, the reference language) or 64
  --backend=NAME    how the program runs: jvm (default), translated to JVM
                    classes, or interp, the interpreter
  --lib PATH        a library unit that the program uses: a .clu file, a .spc
                    file (headings only), a directory with such files, or a
                    directory or .jar file of compiled units; may be given
                    several times
  --compile OUT     compile the units and write them to OUT, a directory or a
                    .jar file; the --lib units are used but not written
  --interface FILE  print the interface of the unit FILE as the text of a
                    .spc file; the library units are used to check it
  --format          print the source file in the project layout: only the
                    indentation changes; with --check, print nothing and
                    exit with 1 if the file is not in that layout
```

Without `--check` or `--print` the program is run: `start_up` is invoked, the
standard streams are those of the process, and file names are relative to the
current directory.

Exit status: that of the program (0, or 255 after an unhandled exception,
which prints `failure: <text>` on standard error); 1 if the program has
errors; 2 for a wrong command line; 3 for an internal error.

### Programs of several units

A program can consist of several source files (units): the program itself,
which defines `start_up`, and library units given with `--lib`.

```
clu --lib lib prog.clu                    # all *.clu and *.spc files in lib/
clu --lib stack.clu --lib queue.clu prog.clu
```

- The modules of all units share one name space. The units are checked
  together, so they can use each other in any order.
- Two units cannot define the same module. A module of a unit hides a module
  of the bundled library with the same name.
- Top-level equates are visible only in their own unit. Shared equates go
  into an include file.
- Only the program defines `start_up`.

`clu --interface unit.clu` prints the interface of a unit: the headings of
its modules, with equates expanded, in the form of a PCLU specification file.
A `.spc` file given with `--lib` is an interface unit. It is enough to check
a program (`--check`); to run it, every module needs its implementation. If
both the interface and the implementation of a module are given, they must
agree. An interface names the width of `int` it was written for and cannot be
used with the other width.

`docs/separate-compilation.md` has the design.

### Compiled units

`--compile` translates units to JVM classes ahead of time and writes them,
with their interfaces and sources, to a directory or a `.jar` file:

```
clu --compile word32 libraries/word32.clu            # a library
clu --compile digest.jar --lib word32 libraries/digest.clu
clu --lib word32 --lib digest.jar prog.clu
clu --compile prog.jar --lib word32 --lib digest.jar prog.clu
clu --lib word32 --lib digest.jar prog.jar
```

- A program is checked against the interfaces of the compiled units only.
  Their sources are analyzed only if the program needs a class they do not
  have: an instance of one of their parameterized modules for a type of
  another unit, or a loop of another unit over one of their iterators.
- Each compiled unit records the width of `int`, the version of the
  implementation and the interfaces of the units it uses. A program whose
  units do not fit together is rejected before it starts, with exit status 1
  and a message that names the unit to compile again.
- A library unit that uses modules of the program is compiled with the
  program's source given with `--lib`.
- The interpreter (`--backend=interp`) runs the sources stored with the
  compiled units.
- The library modules written in CLU are compiled by the build
  (`mvn process-classes` and later phases) and work the same way: on the JVM
  a program is checked against their interfaces and takes their classes; a
  compiled set does not contain them. A build directory whose library is
  older than its sources falls back to analyzing and generating the library;
  `-Dclu.jvm.bundled=false` does so on purpose.

Two libraries are written this way: CLU-word32 (unsigned 32-bit words) and
CLU-digest (SHA-256, RIPEMD-160). Seven Rosetta Code solutions use them;
their golden cases (`testdata/golden-solutions/<task>/main/lib/`) and the
unit cases `word32_ops` and `digest_vectors` bring a copy of the libraries
along.

## Editor support

`vscode/` holds a VS Code extension for CLU, and `clu --lsp` runs the language
server it starts (`org.clu.lsp`, design in `docs/language-server.md`):

- highlighting from a TextMate grammar, indentation in the layout of the
  solutions, snippets, and *CLU: Run File*, which runs the file with the same
  options as the command line;
- the problems of the file while it is typed, judged by the same front end as
  `clu --check`;
- an outline, hover with types, headings, the operation behind an operator and
  the comments above a definition, go to definition (also into the bundled
  library, shown as read-only documents), find references and highlighting,
  also of fields, tags and exception names;
- completion of operations after `type$`, fields after `value.` and the names
  visible at the cursor, also on unfinished lines, and signature help in calls;
- rename, also of fields, tags and exits, refused with a message if the renamed
  program would mean something else, and semantic highlighting of names by what
  they denote;
- formatting of the file or a selection, which only re-indents the lines, as
  `clu --format` does;
- a call hierarchy with the callers of a routine and the routines it calls;
- folding by constructs and arms, a selection that grows by syntax, links on
  the file names of includes, and a search for definitions across the
  workspace;
- go to type definition, and linked editing of the name of a routine in its
  heading and after `end`.

The settings `clu.intBits` and `clu.libraries` (library units, as `--lib`)
apply to the run command and to the server alike.

```
./mvnw package                         # builds target/clu-jvm.jar
cd vscode && npm ci && npm test        # client and grammar tests
npm run package                        # copies the jar, writes clu-0.6.0.vsix
code --install-extension clu-0.6.0.vsix
```

## Technical details

[`docs/README.md`](docs/README.md) describes how programs are run, the
packages, the parts of the library that are not implemented, the tests, the
test data and the design of the front end. The designs of the larger parts are in
[`docs/separate-compilation.md`](docs/separate-compilation.md),
[`docs/bytecode-backend.md`](docs/bytecode-backend.md) and
[`docs/language-server.md`](docs/language-server.md).
