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
| Bytecode back end | not started |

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
  --check         check the program and report problems, do not run it
  --print         print the parsed program as CLU source text
  --int-bits=N    width of int: 32 (default, the reference language) or 64
```

Without `--check` or `--print` the program is run: `start_up` is invoked, the
standard streams are those of the process, and file names are relative to the
current directory.

Exit status: that of the program (0, or 255 after an unhandled exception,
which prints `failure: <text>` on standard error); 1 if the program has
errors; 2 for a wrong command line; 3 for an internal error.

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

`src/test/resources/golden-pass.txt` lists the golden cases that pass. A
listed case that fails breaks the build; the list may only grow
(`-Dclu.golden.update=true` rewrites it). Cases that took the reference
implementation three seconds or more are skipped unless
`-Dclu.golden.slow=true` is given; they take several minutes each.
`target/golden-report.txt` has the result and the CPU and wall-clock time of
every case.

The golden cases run in parallel, each in a working directory of its own:
`-Dclu.golden.threads=N` cases at a time, by default half the number of
available processors. The time limit of a case, `-Dclu.golden.timeout=SECONDS`
(default 60), counts the CPU time of the program, so it does not depend on the
load of the machine; it only has to catch programs that do not end.

`scripts/check_golden.sh` checks the built jar end to end with the oracle
harness in WSL (`check_impl.py`).

Two larger comparisons with the reference run only on request; their data is
made in the oracle harness (see its README) and read from there:

```
# about 5,000 variants of the corpus programs with one change each: the
# static analysis must accept exactly the variants the reference accepts
./mvnw test -Dtest=MutationCampaignTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dclu.mutants=//wsl.localhost/Ubuntu/home/sz/clu-scratch/mutants
#   with -Dclu.mutants.oracle=oracle64-jon -Dclu.mutants.intBits=64 for a 64-bit int

# random programs: their output must be that of the reference
./mvnw test -Dtest=DifferentialTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dclu.random=//wsl.localhost/Ubuntu/home/sz/clu-scratch/random32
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

Speed: the golden cases run about 3.5 to 5 times slower than the natively
compiled reference programs.

## Design notes

- The frontend is a library: it works on text in memory, never exits and has
  no global state. Lexer and parser do not fail; they return a result together
  with a list of diagnostics, and the syntax tree contains `Bad` nodes where
  the text made no sense. Every token and every tree node carries its source
  range, comments stay in the token list, and identifiers keep their spelling
  (CLU identifiers are case-insensitive). This is what an editor integration
  needs.
- `org.clu.lex`, `org.clu.ast`, `org.clu.parse` and `org.clu.sema` do not
  depend on the interpreter or the command line.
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
