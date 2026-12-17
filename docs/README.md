# CLU-jvm: technical details

How programs are run, the packages, the parts of the library that are not
implemented, the tests, the test data and the design of the front end of
[CLU-jvm](../README.md). Paths are relative to the root of the repository.

## Packages

| Part | Packages |
|---|---|
| Source texts, diagnostics, language options | `org.clu.source`, `org.clu.diag`, `org.clu.LanguageOptions` |
| Lexer | `org.clu.lex` |
| Parser and syntax tree | `org.clu.parse`, `org.clu.ast` |
| Static analysis | `org.clu.sema` |
| Interpreter and run-time library | `org.clu.interp`, `org.clu.rt` |
| Bytecode back end | `org.clu.ir`, `org.clu.jvm` |
| Formatter (`clu --format`, also used by the language server) | `org.clu.format` |
| Language server | `org.clu.lsp`; the VS Code extension is in `vscode/` |
| Debugger (DAP) | `org.clu.dap`; its hooks in the interpreter are in `org.clu.interp` |
| Command line | `org.clu.cli` |

## Library

Not implemented, because they only make sense inside PCLU: the low-level
types (`_vec`, `_obj`, `_cvt`, `_chan`, `_bytevec`, `_wordvec`, ...) and the
routines that need them (`_read_link`, `_rusage`, ...), heap dumps (`_gcd`,
`gc_dump`, `gc_read`), processes and signals (`_job`, `_signal`, `_event`),
profiling (`_gprof`), and terminal control (`_ioctl`, `_select`). No stream is
a terminal: the terminal operations of `stream` behave as for a file. A
routine that is specified in `src/main/resources/org/clu/lib/builtin.spc` but
has no implementation ends the program with `failure: <name> is not
implemented`.

## How programs are run

Programs run on the bytecode back end by default (`--backend=jvm`), or on the
interpreter (`--backend=interp`). Both start from the same checked syntax tree
and share the run-time library in `org.clu.rt`, so every library operation
has one implementation.

### Bytecode back end

The bytecode back end translates each routine instance to a JVM class when the
program first invokes it. `docs/bytecode-backend.md` has the details and the
reasons; the sections named here are its sections.

- `org.clu.ir.Lower` turns the syntax tree of a routine instance, with all
  type parameters bound, into a typed intermediate form; `org.clu.jvm.Gen`
  writes class files from it with the ClassFile API of the JDK (sections 2
  and 3).
- A routine instance is a class with one static method, invoked with
  `invokestatic`. The class loader of the program generates each class when
  the JVM first resolves its name, which is also how the instances of
  parameterized modules come about while the program runs (sections 4 and 5).
- An iterator is copied for every `for` statement over it, and it invokes an
  object of a class made for the body of that loop (section 6).
- A routine signals by setting a pending exception that the caller tests after
  the invocation. Inside a method an exception is thrown to a handler in the
  same method, which the JIT compiler turns into a jump (section 7).
- Methods larger than the 8000 bytes that HotSpot still compiles are measured
  and cut into parts (section 9).
- The library modules written in CLU are compiled by the build. Units
  compiled ahead of time with `--compile` carry their interfaces and sources,
  and a program is checked against their interfaces only (section 5).

### Interpreter

The interpreter translates a routine, when it is first invoked, into a tree of
executable nodes, once per combination of actual parameters of the routine and
of its cluster. In such an instance every type is known, so operations are
bound to their implementations and variables of the types `int`, `bool`,
`char` and `real` are unboxed.

The debugger runs programs on the interpreter in a debug mode, in which every
statement of the program's own code reports itself and every activation is
kept on a stack (`docs/debugger.md`).

### Library and behavior

The library has two parts, both in `src/main/resources/org/clu/lib`:

- `builtin.spc` specifies the built-in types and the routines implemented in
  Java (`org.clu.rt`, and `org.clu.interp.Builtins` for the interpreter).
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

### Speed

The interpreter runs the golden cases about 3.5 to 5 times slower
than the natively compiled reference programs. The bytecode back end needs
about 0.3 s to start. On 38 benchmark programs (the golden cases that ran
longest when the golden outputs were made), start included, the geometric mean of its
time over the reference's is 0.96; over the 22 programs for which the
reference takes a second or more it is 0.51, and the fastest run in a
tenth of the reference's time (`docs/bytecode-backend.md`, section 13).

A program on the command line is not checked for interrupts, which makes
loops up to five times faster; the tests turn the checks on to stop
programs that do not end (`-Dclu.jvm.cancellable=true`).

## Tests

`./mvnw verify` runs

- unit tests of lexer, parser, static analysis, interpreter and bytecode back end,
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
  (`SemanticTokensCorpusTest`, `SemanticTokensTest`); formatting through the
  protocol (`FormattingTest`); the call hierarchy of every routine of the
  golden sources, checked against find references
  (`CallHierarchyCorpusTest`, `CallHierarchyTest`); folding and selection
  ranges of every CLU source of the test data and the book examples
  (`RangesCorpusTest`, `RangesTest`); document links (`LinksTest`) and
  workspace symbols (`WorkspaceSymbolsTest`); type definition
  (`TypeDefinitionTest`, and at every declared variable in
  `NavigationCorpusTest`); and a thousand broken variants of golden
  sources, on which no request may fail (`RobustnessTest`).
- the debugger (`org.clu.dap`): the protocol in this JVM (`DebuggerTest`),
  expressions, conditions, logpoints and changed variables (`ExpressionTest`);
  the golden cases in debug mode, which must give the same output
  (`GoldenTest`); and Step Into through 30 golden programs, reading the stack
  and the variables at every stop (`StepCorpusTest`).
- the formatter (`org.clu.format`): a small text for each rule
  (`FormatterTest`), and every CLU source of the test data and the book
  examples, whose tokens must not change and whose `end` lines must be
  aligned with their openers (`FormatCorpusTest`). `VscodeGrammarTest` checks
  that the grammar of the extension knows every reserved word and library
  type; `npm test` in `vscode/` runs the unit tests of the client and the
  snapshot tests of the grammar.

`src/test/resources/golden-pass.txt` lists the golden cases that pass. A
listed case that fails breaks the build; the list may only grow
(`-Dclu.golden.update=true` rewrites it). Cases that took the reference
implementation three seconds or more are skipped unless
`-Dclu.golden.slow=true` is given; they take several minutes each. On the
interpreter, so are the cases in `src/test/resources/golden-interp-slow.txt`,
which the reference runs quickly but which take the interpreter 30 seconds or
more.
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

A development script (in `scripts/`, which is not part of the repository)
also checks the built jar end to end with the oracle harness
(`check_impl.py`).

Two larger comparisons with the reference run only on request; their data is
made in the oracle harness (see its README) and read from there:

```
# about 5,000 variants of the corpus programs with one change each: the
# static analysis must accept exactly the variants the reference accepts
./mvnw test -Dtest=MutationCampaignTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dclu.mutants=/path/to/mutants
#   with -Dclu.mutants.oracle=oracle64-jon -Dclu.mutants.intBits=64 for a 64-bit int
#   (oracle64-jon is the directory of the 64-bit PCLU build in the oracle harness)

# random programs: their output must be that of the reference
./mvnw test -Dtest=DifferentialTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dclu.random=/path/to/random32
#   with -Dclu.random.intBits=64 for the programs made for a 64-bit int
```

They write `target/mutants-report.tsv` and `target/differential-report.txt`.

## Design notes

- The frontend is a library: it works on text in memory, never exits and has
  no global state. Lexer and parser do not fail; they return a result together
  with a list of diagnostics, and the syntax tree contains `Bad` nodes where
  the text made no sense. Every token and every tree node carries its source
  range, comments stay in the token list, and identifiers keep their spelling
  (CLU identifiers are case-insensitive). The frontend finds the files of
  `# include` through a `SourceResolver`, so an editor can supply unsaved
  text. This is what an editor integration needs.
- `org.clu.lex`, `org.clu.ast`, `org.clu.parse` and `org.clu.sema` do not
  depend on the interpreter or the command line, and the language server
  (`org.clu.lsp`) uses only them and the formatter; the formatter
  (`org.clu.format`) uses only the lexer and the parser. A test checks the
  imports of both.
- The width of `int` is a language option (`LanguageOptions`), 32 bits by
  default. Golden outputs exist for both widths (`testdata/golden`,
  `testdata/golden64`).

## Test data

`testdata/` is a copy of the data of the oracle harness, the separate
repository that builds PCLU, holds the Rosetta Code corpus and makes the golden
outputs; a development script copies it:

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
