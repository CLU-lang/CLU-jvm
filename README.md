# CLU-jvm

An implementation of the CLU programming language on the JVM.

The language is the one of the CLU Reference Manual (MIT/LCS/TR-225) as the
Portable CLU compiler (PCLU) accepts it. The behavior of programs is checked
against golden outputs produced by a PCLU build with a 32-bit `int`
(`testdata/`, see `testdata/pclu-notes.md`); with `--int-bits=64`, against
those of a PCLU build with a 64-bit `int`.

## Status

| Part | State |
|---|---|
| Lexer (`org.clu.lex`) | done |
| Parser and syntax tree (`org.clu.parse`, `org.clu.ast`) | done; parses the whole corpus |
| Static analysis (`org.clu.sema`) | done; accepts every corpus program the reference compiler accepts |
| Interpreter (`org.clu.interp`, `org.clu.rt`) | runs the golden cases; see below for what is missing |
| Editor support (`vscode/`, `org.clu.lsp`) | a VS Code extension and a language server: highlighting, problems while typing, outline, hover, go to definition, find references, completion, signature help, rename, semantic highlighting; see below |
| Bytecode back end | the default since M8 of `docs/bytecode-backend.md`: runs every golden case and every conformance test without the interpreter; methods too large for the JVM are cut; units can be compiled ahead of time (`--compile`); the library modules written in CLU are compiled by the build; two rounds of performance work (M9a, M9b) done; the Rosetta tasks once too slow for the interpreter are solutions now (M9c) |

The library covers the built-in types, the PCLU libraries `misc.lib` and
`useful.lib` (string routines, sorting, `heap`, `table`, `maybe`, `time`,
`xref`, bit operations, hashes, hex and octal numbers, math routines), all
operations of `stream`, `pstream` and the `print` operations, `istream` and
the `encode`/`decode` operations, `file_spec`, `# include`, and the system
routines (environment, process, files and links, `unix_cmd`, host
addresses). The routines of the garbage collector interface signal
`not_applicable`, as PCLU's `etc.spc` prescribes for other implementations.

Not implemented, because they only make sense inside PCLU: the low-level
types (`_vec`, `_obj`, `_cvt`, `_chan`, `_bytevec`, `_wordvec`, ...) and the
routines that need them (`_read_link`, `_rusage`, ...), heap dumps (`_gcd`,
`gc_dump`, `gc_read`), processes and signals (`_job`, `_signal`, `_event`),
profiling (`_gprof`), and terminal control (`_ioctl`, `_select`). No stream is
a terminal: the terminal operations of `stream` behave as for a file. A
routine that is specified in `src/main/resources/org/clu/lib/builtin.spc` but
has no implementation ends the program with `failure: <name> is not
implemented`.

`# include "name"` brings in the equates of another file: a name without a
directory is looked up next to the including file, and a name without a
suffix gets `.equ`. The frontend finds the file through a `SourceResolver`, so
an editor can supply unsaved text.

## Building

Requires JDK 25. Maven is fetched by the wrapper.

```
. scripts/env.sh          # Git Bash; sets JAVA_HOME (PowerShell: . .\scripts\env.ps1)
./mvnw verify
java -jar target/clu-jvm.jar testdata/golden/100_doors/prog1/src.clu
```

`scripts/env.*` point at a JDK path of the development machine; set `CLU_JDK`
to use another one, or just have a JDK 25 in `JAVA_HOME`.

## Command line

```
clu [options] <source.clu> [arguments of the program]
clu [options] <compiled program: a directory or .jar> [arguments of the program]
clu [options] --compile <out> <unit.clu>...
clu [options] --interface <unit.clu>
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

The first real libraries are CLU-word32 (unsigned 32-bit words) and
CLU-digest (SHA-256, RIPEMD-160), kept in the oracle repository under
`libraries/`. Seven Rosetta Code solutions use them; their golden cases
(`testdata/golden-solutions/<task>/main/lib/`) and the unit cases
`word32_ops` and `digest_vectors` bring a copy of the libraries along.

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
  library, shown as read-only documents), find references and highlighting;
- completion of operations after `type$`, fields after `value.` and the names
  visible at the cursor, also on unfinished lines, and signature help in calls;
- rename, refused with a message if the renamed program would mean something
  else, and semantic highlighting of names by what they denote.

The settings `clu.intBits` and `clu.libraries` (library units, as `--lib`)
apply to the run command and to the server alike.

```
. scripts/env.sh && ./mvnw package     # builds target/clu-jvm.jar
cd vscode && npm ci && npm test        # client and grammar tests
npm run package                        # copies the jar, writes clu-0.3.0.vsix
code --install-extension clu-0.3.0.vsix
```

## Tests

`./mvnw verify` runs

- unit tests of lexer, parser, static analysis and interpreter,
- the corpus tests: every program scans, parses (and prints back to the same
  tree) and passes the static analysis,
- the golden cases (`GoldenTest`): each program must produce exactly the
  standard output, standard error and exit status of the reference
  implementation,
- the compile-time cases (`RejectTest`, `testdata/reject*`, `testdata/accept*`):
  wrong programs, each with a `% error` comment on the line that must get an
  error, and correct programs at the edges of the rules. The reference
  implementation agrees with every case; the messages are not compared.
- the same for programs of several units: golden cases in
  `testdata/golden-units` and `testdata/golden64-units` (`src.clu` with the
  library units in `lib/`), and wrong programs in `testdata/units-reject`
  (`UnitRejectTest`).
- the language server (`org.clu.lsp`): the protocol in this JVM on piped
  streams (`ServerTest`, `FeaturesTest`); every golden source without
  problems and every compile-time case with the problems its markers ask for
  (`CorpusLspTest`); go to definition of every name of every golden source
  (`NavigationCorpusTest`); completion and signature help at about 5,000
  places of golden sources whose line is cut off there
  (`CompletionCorpusTest`, `CompletionTest`); about 1,000 renames in golden
  programs, each run by the interpreter, which must print the same as before
  (`RenameCorpusTest`, `RenameTest`); semantic tokens of every name
  (`SemanticTokensCorpusTest`, `SemanticTokensTest`); and a thousand broken variants of golden sources,
  on which no request may fail (`RobustnessTest`). `VscodeGrammarTest` checks
  that the grammar of the extension knows every reserved word and library
  type; `npm test` in `vscode/` runs the unit tests of the client and the
  snapshot tests of the grammar.

`src/test/resources/golden-pass.txt` lists the golden cases that pass. A
listed case that fails breaks the build; the list may only grow
(`-Dclu.golden.update=true` rewrites it). Cases that took the reference
implementation three seconds or more are skipped unless
`-Dclu.golden.slow=true` is given; they take several minutes each.
`target/golden-report.txt` has the result and the CPU and wall-clock time of
every case.

Every golden set also runs on the bytecode back end, with pass lists of its
own (`golden-jvm-pass.txt`, `golden64-jvm-pass.txt`, ...) and reports in
`target/golden-jvm-report.txt` and so on. Every generated class goes through
the class-file verifier, and no generated method may have more than 8000 bytes
of code. A case the back end cannot run counts as unsupported; the test prints
the most frequent reasons.

On the bytecode back end a program is checked against the interfaces of the
library modules written in CLU and takes the classes the build compiled, as
on the command line. Some golden sets run on it in three more ways, with the
same pass lists: with every class made from its key alone, as when a class
compiled ahead of time names it, and with the classes of the library
generated from its sources (`golden-jvm-keys-report.txt`); with all
units compiled ahead of time (`-jvm-compiled`); for the programs of
several units, with only the library units compiled (`-jvm-libraries`); and
with every statement in a method of its own, the library included, which
tests the cutting of large methods (`-jvm-cut`; `-Dclu.cut=every` does the
same on the command line).

The golden cases run in parallel, each in a working directory of its own:
`-Dclu.golden.threads=N` cases at a time, by default half the number of
available processors. The time limit of a case, `-Dclu.golden.timeout=SECONDS`
(default 60), counts the CPU time of the program, so it does not depend on the
load of the machine; it only has to catch programs that do not end.

`scripts/check_golden.sh` checks the built jar end to end with the oracle
harness (`check_impl.py`).

Two larger comparisons with the reference run only on request; their data is
made in the oracle harness (see its README) and read from there:

```
# about 5,000 variants of the corpus programs with one change each: the
# static analysis must accept exactly the variants the reference accepts
./mvnw test -Dtest=MutationCampaignTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dclu.mutants=/path/to/mutants
#   with -Dclu.mutants.oracle=oracle64-jon -Dclu.mutants.intBits=64 for a 64-bit int

# random programs: their output must be that of the reference
./mvnw test -Dtest=DifferentialTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dclu.random=/path/to/random32
#   with -Dclu.random.intBits=64 for the programs made for a 64-bit int
```

They write `target/mutants-report.tsv` and `target/differential-report.txt`.

## How programs are run

The interpreter translates a routine, when it is first invoked, into a tree of
executable nodes, once per combination of actual parameters of the routine and
of its cluster. In such an instance every type is known, so operations are
bound to their implementations and variables of the types `int`, `bool`,
`char` and `real` are unboxed.

The library has two parts, both in `src/main/resources/org/clu/lib`:

- `builtin.spc` specifies the built-in types and the routines implemented in
  Java (`org.clu.interp.Builtins`).
- `bigint.clu`, `date.clu`, `file_name.clu`, `file_spec.clu` and the files in
  `pclu/` (among them `pstream.clu`) are library modules written in CLU, taken from the Portable CLU distribution
  (`pclu/NOTICE.txt`); they are compiled like user code. `table`, `maybe`
  and `array_replace` are rewritten without the low-level types of PCLU.
  The top-level equates of each file are local to it.

Behavior follows the reference implementation where it differs from the
manual; `testdata/pclu-notes.md` lists these points (single-precision reals,
real constants with seven digits, `failure` for unhandled exceptions, and so
on). Faults of PCLU are corrected in the reference implementation, and this
implementation follows the corrected behavior: `sqrt`, `exp`, `sin`, `cos`
and `tan` (not implemented in PCLU), the division and remainder of `bigint`
(this implementation runs PCLU's `bigint.clu` with the same fix; see
`testdata/spec/bigint_arith`), the bit operations and hash
routines, `int$print` and the printing of deeply nested values, the istream
file format and the checks of `decode`, `array$trim`, array bounds beyond the
int range (a failure, as the manual says), `int$parse` (bad format before
overflow), `real$parse` of a blank string, and `real$mantissa`,
`real$exponent`, `e_form`, `f_form` and `g_form` of zero, infinities and NaN,
which never returned (sections "Bit operations", "Printing", "Binary
streams", "Arrays", "Integers", "Reals" and "Libraries" of
`testdata/pclu-notes.md`).

The static analysis rejects the programs the reference compiler rejects
(section "Compile-time checking"), including two rules beyond the reference
manual: in one module a name cannot stand both for a routine, cluster or type
and for a local name, and an `others` arm of a `tagcase` is an error when
every tag has an arm. As in PCLU, the value of an equate, and an operator
whose operands are constants, are computed when the program is compiled; if
that signals, the program has an error. The only warning is PCLU's: own
variables of which none is initialized. An istream file is a sequence of 8-byte
little-endian words, the same for both widths of `int`
(`org.clu.rt.CluIstream`).

Speed: the interpreter runs the golden cases about 3.5 to 5 times slower
than the natively compiled reference programs. The bytecode back end needs
about 0.4 s to start. On 38 benchmark programs (the golden cases that ran
longest when the golden outputs were made), start included, the geometric mean of its
time over the reference's is 1.10; over the 23 programs for which the
reference takes a second or more it is 0.59, and the fastest run in an
eighth of the reference's time (`docs/bytecode-backend.md`, section 14).

A program on the command line is not checked for interrupts, which makes
loops up to five times faster; the tests turn the checks on to stop
programs that do not end (`-Dclu.jvm.cancellable=true`).

## Design notes

- The frontend is a library: it works on text in memory, never exits and has
  no global state. Lexer and parser do not fail; they return a result together
  with a list of diagnostics, and the syntax tree contains `Bad` nodes where
  the text made no sense. Every token and every tree node carries its source
  range, comments stay in the token list, and identifiers keep their spelling
  (CLU identifiers are case-insensitive). This is what an editor integration
  needs.
- `org.clu.lex`, `org.clu.ast`, `org.clu.parse` and `org.clu.sema` do not
  depend on the interpreter or the command line, and the language server
  (`org.clu.lsp`) uses only them; a test checks its imports.
- The width of `int` is a language option (`LanguageOptions`), 32 bits by
  default. Golden outputs exist for both widths (`testdata/golden`,
  `testdata/golden64`).

## Test data

`testdata/` is a copy of the oracle harness data, made by
`scripts/sync_testdata.py`:

| Path | Contents |
|---|---|
| `testdata/corpus/rosetta/` | CLU programs from Rosetta Code, one directory per task |
| `testdata/corpus/data/` | input files many programs read (`unixdict.txt`) |
| `testdata/corpus/input/` | standard input, arguments and files prepared for single programs |
| `testdata/golden/` | expected stdout, stderr and exit status per program, with the input of the case |
| `testdata/golden64/` | the same from the 64-bit build, run with `--int-bits=64` |
| `testdata/golden-solutions/`, `testdata/golden64-solutions/` | the same for the new Rosetta Code solutions of the oracle harness (`solutions/`), from the 32-bit and the 64-bit build |
| `testdata/golden-units/`, `testdata/golden64-units/` | golden cases for programs of several units: `src.clu`, the library units in `lib/`, and the expected output |
| `testdata/units-reject/` | wrong programs of several units; `expected.tsv` has the verdict of the reference, which accepts some of them (`README.md` there) |
| `testdata/spec/`, `testdata/spec64/` | conformance tests derived from the reference manual (`int`, `array$trim`) and, for the bit operations and hash routines, from `testdata/pclu-notes.md` |
| `testdata/lib/`, `testdata/lib64/` | tests of the libraries and of `stream`, expected output from the reference |
| `testdata/reject/`, `testdata/reject64/` | wrong programs (and programs that deserve a warning); `expected.tsv` has the verdict and first message of the reference |
| `testdata/accept/`, `testdata/accept64/` | correct programs at the edges of the compile-time rules |
| `testdata/pclu-notes.md` | PCLU behavior a compatible implementation has to reproduce |

The programs in `testdata/corpus/rosetta/` and their copies in
`testdata/golden/` come from [Rosetta Code](https://rosettacode.org/wiki/Category:CLU)
and are available under the GNU Free Documentation License 1.3; see
`testdata/corpus/README.md`.

The tests compare these files byte for byte. `.gitattributes` therefore
disables line-ending conversion under `testdata/`.
