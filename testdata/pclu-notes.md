# PCLU behavior relevant to a compatible implementation

Observations from the oracle builds (see `ORACLES.txt`), gcc 15.2, Ubuntu 26.04.
"oracle32" is the reference; the 64-bit builds are mentioned where they differ.
"oracle64-jon" is the reference for a 64-bit `int` (`golden64/`).
The specification is the CLU Reference Manual (Liskov et al., MIT/LCS/TR-225,
October 1979), cited below as "the manual".

## The patches

`oracle32` is jon2allen/pclu `master` (8951bc7) plus the patch series in
`oracle-patches/oracle32/`, applied by `scripts/build_oracles.sh`:

| Patch | Change |
|---|---|
| 0001 | Build with `-msse2 -mfpmath=sse` (see "x87 excess precision" below) |
| 0002 | Build with `-fwrapv` |
| 0003 | `int$add`, `sub`, `mul`, `parse`: exact overflow detection |
| 0004 | `int$power`: exact, signals `overflow` |
| 0005 | `int$div`, `int$mod`: correct for `leastint` and the divisor -1 |
| 0006 | `int$from_to`, `int$from_to_by`: stop at the end of the range; step 0 yields forever |
| 0007 | Compiler: exact overflow checks in the inline code for `+`, `-` and `for` loops over `int$from_to(_by)`; `code/cmp/*.c` regenerated |
| 0008 | Bit operations of `useful.lib` (`i_get`, `i_shift`, ...) and `hash`, `hash_int`: see "Bit operations" below |
| 0009 | `int$print` of the least int; `variant$print` of a value too deep to print: see "Printing" below |
| 0010 | `istream`: one file format for every `int` width; `encode`/`decode` check their data: see "Binary streams" below |
| 0011 | `array$trim` as the manual defines it: see "Arrays" below |
| 0012 | `real$mantissa` and `real$exponent` of 0.0, an infinity and NaN |
| 0013 | `e_form`, `f_form` and `g_form` of an infinity or NaN |
| 0014 | `real$parse` of an empty or blank string signals `bad_format` |
| 0015 | Arrays keep legal bounds; `int$parse` checks the format: see "Arrays" below |
| 0016 | `sqrt`, `exp`, `sin`, `cos` and `tan` implemented |
| 0017 | The garbage collector's warnings are not printed |
| 0018 | `bigint`: the quotient and remainder of `div` and `mod` |
| 0019 | Compiler: a multiple assignment computes all values before it assigns them: see "Multiple assignment" below |
| 0020 | Compiler: conversions to `any` in multiple assignments, `for` statements and of values of type parameters: see "The type any" below |
| 0021 | Compiler: a carriage return directly before a newline ends a comment: see "Line ends" below |
| 0022 | `stream$getl` copies the newline that `create_input` adds to the scripts of the stream: see "String streams" below |
| 0023 | `stream$gets` on a string stream adds no newline that the string did not lack: see "String streams" below |
| 0024 | `date_sub` uses the Gregorian leap-year rule: see "Libraries" below |
| 0025 | `link_file` and `symlink_file` pass the characters of the file names: see "Libraries" below |
| 0026 | `_local_time` is in `lowlev.lib`: see "Libraries" below |
| 0027 | `real$r2i`, `trunc`, `power`, `exponent`, `mantissa` and `parse` signal as the manual specifies: see "Reals" below |
| 0028 | `date_sub` moves a day the month lacks after subtracting years: see "Libraries" below |
| 0029 | Compiler: an `int` argument without a `CLU_n` constant (a literal converted to `any`, a large actual parameter) is written as its value: see "The type any" below |

Patches 0007, 0019 to 0021 and 0029 change the compiler, which is written in CLU
(`cmpclu/`) and shipped as generated C (`code/cmp/`). The C files were
regenerated in two bootstrap stages; a third stage reproduces them byte for
byte. Note that
`make newcompiler` in this tree recurses forever (`cmpclu/Makefile` changes to
a nonexistent `../cmp`); run the steps by hand:
`cd cmpclu && make lib && ../exe/pclu '#xf' cmp.xfile '#opt' time '#ccopt' 0 '#co' *.clu`,
then `cd code/cmp && make` and move `pclu` to `exe/`.

`oracle64-jon` is jon2allen/pclu `64_bit_branch` (8d10308) plus
`oracle-patches/oracle64-jon/`: patches 0002 to 0007 of oracle32 in a different
order (0001 is not needed on x86-64, which always uses SSE2), with `code/cmp/*.c`
regenerated in the same way, and 0008 to 0029 of oracle32 as 0007 to 0028.

`oracle64-oclu` is OpenCLU/pclu (5211b19) plus `oracle-patches/oracle64-oclu/`:
the same changes, rewritten for OpenCLU's reformatted sources, and one more
patch (0005). In OpenCLU `int` is 64 bits wide, but `intOPleastint`,
`intOPmaxint` and `intOPsqrtmax` had their 32-bit values: -2147483648 counted
as the smallest `int`, so `-(-2147483648)`, `abs(-2147483648)` and
`-2147483648 * 2` signalled `overflow`, and `real$r2i` signalled `overflow`
above 2147483647. Patch 0005 gives them their 64-bit values. Patches 0008
and 0009 are those of oracle32; OpenCLU's `oneof$print` had the same fault
as `variant$print`, so its 0009 corrects both; 0010 to 0028 are those of
oracle32, adapted where OpenCLU's code differs. OpenCLU needs no counterpart
of 0029: its commit 8388319 made the same correction. In OpenCLU,
`cd cmpclu && make lib regen` regenerates the compiler's C files (its
`cmp.xfile` names no `bindir`; the Makefile passes `-bindir ../code/cmp`).

## Integers

The manual (Appendix II.3, p. 101): the range of `int` is implementation
defined, `[Int_Min, Int_Max]` with `Int_Min < 0 < Int_Max`, and "an overflow
exception is signalled by an operation if the result of that operation would
lie outside this interval". `power` signals `negative_exponent` and
`overflow`, and `Power(0, 0) = 1`. `div` and `mod` are defined by
`arg1 = arg2*q + r` with `0 <= r < |arg2|`. `from_to_by(a, b, c)` yields
`a, a+c, a+2c, ...` while the value is `<= b` (`c > 0`) or `>= b` (`c < 0`), and
yields `a` forever if `c = 0`.

`int` is 32 bits on oracle32 and 64 bits on the 64-bit builds. Both are
allowed by the manual; the reference here is 32 bits.

Unpatched PCLU (all three code bases share this code) deviates from the
manual. Values for 32 bits:

| Case | Unpatched | Manual and oracle32 |
|---|---|---|
| `100000 * 30000` | `-1294967296` (logic error in the old `intOPmul` check) | `overflow` |
| `-2147483647 - 2` | `2147483647` (gcc removes the check, which relies on undefined behavior) | `overflow` |
| `0 - leastint` | `-2147483648` (inline code negates the subtrahend) | `overflow` |
| `-1 - leastint` | `overflow` | `2147483647` |
| `leastint + leastint` | `0` | `overflow` |
| `2 ** 31`, `3 ** 20` | `-2147483648` (`pow()` on doubles; only `errno` checked) | `overflow` |
| `leastint / -1` | process dies with SIGFPE | `overflow` |
| literal `393900588225` | wraps silently to `-1236403007` | compile error "Integer value overflowed" |
| `for i: int in int$from_to(2147483646, 2147483647)` | never ends | two iterations |
| `int$from_to_by(7, 0, 0)` called through an `itertype` variable | yields 7 once (the inline loop yields it forever) | yields 7 forever |

On the 64-bit builds the same code is affected at the 64-bit limits. In
addition, `int$power` there is inexact above 2^53 (`7 ** 20` yields
`79792266297612000`). The patches fix this on all three builds.

`tests/spec/` checks all of this for a 32-bit `int`, `tests/spec64/` for a
64-bit `int`. Their expected output is computed from the manual's definitions
(`tests/spec/gen_int_tests.py`, with `--bits 64` for `tests/spec64/`), not taken
from an implementation. All three oracles pass the tests for their width.

Known remaining deviation: the parts of the runtime written in CLU
(`sys/clu`, `lib/clu`, shipped as generated C in `code/sysclu` and
`code/libclu`, e.g. `bigint`) were not regenerated with the patched compiler,
except `bigint`, `istream`, `stream` and `dparse` (patches 0010, 0018, 0022,
0023 and 0024).
Their inline `+`, `-` and loops still have the old edge cases at `leastint`
and `Int_Max`. That affects only arithmetic inside those library routines.

**`int$parse` checks the format first.** With the exact overflow check of
patch 0001, `int$parse` signalled `overflow` as soon as the digits overflowed,
also for a string that is not an integer literal (`"2500000000.5"`). It now
checks the whole string and signals `bad_format` first, as PCLU did before
that patch for such strings (`tests/lib/lib_array_bounds`).

## Rosetta Code programs that need a 64-bit int

Several Rosetta Code solutions were written for a 64-bit PCLU. With the
reference semantics they behave as follows (see `golden/index.tsv`):

- Digital root and Eban numbers do not compile: they contain integer literals
  outside the 32-bit range (unpatched oracle32 wrapped them silently).
- Population count, Pseudo-random numbers/Middle-square method and "Show the
  decimal value of a number of 1s appended with a 3, then squared" signal
  `overflow` in `**` (unpatched oracle32 printed wrong values).
- Fibonacci sequence, Kaprekar numbers, Summation of primes and Zsigmondy
  numbers signal `overflow`, as they did before the patches.

No other program in the corpus changed its output when the patches were
applied.

`golden64/` holds the outputs of the same corpus from `oracle64-jon` (patched)
for an implementation with a 64-bit `int`. It has 223 cases: those of
`golden/` plus Digital root and Eban numbers. Its `index.tsv` compares each
case with `oracle32`: 214 cases are identical, the 7 above that overflow on
32 bits differ, and the 2 that do not compile on 32 bits have no 32-bit
counterpart (`n/a`). All 9 print exactly the output shown on the Rosetta Code
page. The patched `oracle64-oclu` produces the same output as `oracle64-jon`
for every program that does not depend on the clock or on `random`.

## Unhandled signals

An exception of an invoked routine that the invoking routine neither handles
nor resignals becomes `failure("<name>")` in the invoking routine; the results
of the exception are dropped. (The manual words the string as
`"unhandled exception: <name>"`.) A `failure` passes through every routine
unchanged. An `others (n: string)` arm that catches it gets `"failure"`.

A procedure with results that reaches its end without a `return` signals
`failure("no return values")`.

A failure that leaves `start_up` prints `failure: <string>` on standard error
and the program exits with status 255; an unhandled `overflow` thus prints
`failure: overflow`. Output written to `primary_output` before that point is
kept.

The body of a `for` statement is not in the scope of the handlers of the
iterator: an exception raised in the loop body goes to the handlers around the
`for` statement, even if the `yield` that ran the body is itself inside an
`except` statement of the iterator.

## x87 excess precision

With the stock 32-bit flags gcc uses the x87 FPU. `_unparse_real` in the
runtime keeps the mantissa in a `float` and compares it with `0.1`; with x87
excess precision this comparison goes wrong for some values, so for example
`f_form(1.0, 2, 3)` returns `"0.000"`. Patch 0001 avoids this. The 64-bit
builds use SSE anyway and are not affected.

## Output formats

| Expression | Output (all oracles) |
|---|---|
| `real$unparse(1.0/3.0)` | `3.333333e-01` |
| `real$unparse(100.0)` | `1.000000e+02` |
| `f_form(1.0/3.0, 2, 10)` | `0.3333333130` |
| `bigint$unparse(bigint$i2bi(12345))` | `12345` (with leading blanks before the `array$trim` patch, see "Arrays") |

## Reals

On all three oracles a `real` is an IEEE single-precision number (`float` in
the runtime), not a double:

- `16777216.0 + 1.0` is `16777216.0`. `real$unparse` prints with C's `%e`,
  that is 7 significant digits. The manual (Appendix II.4, p. 102) only
  requires a precision of at least 7 digits.
- Arithmetic does not signal `overflow` or `underflow`; a result can be an
  infinity or a NaN. Only `real$div` checks its divisor (`zero_divide`).
- `real$r2i` truncates toward zero (`real$r2i(2.9)` is `2`, `real$r2i(-2.9)`
  is `-2`); the manual specifies rounding.

**Real constants have 7 significant digits.** The compiler writes a real
constant into the C code with `real$unparse`, and the C compiler reads it
back. A literal with more digits therefore loses precision: `3.14159265`
becomes the single-precision number nearest to `3.141593`, and
`f_form(3.14159265, 2, 9)` prints `3.141593040`.

The compiler also evaluates an operator whose operands are constants, and the
whole right side of an equate, at compile time, and writes the result as a
constant in the same way. So `1.0/3.0` is the number nearest to `3.333333e-01`
and `f_form(1.0/3.0, 2, 10)` prints `0.3333333130`, whereas with
`one: real := 1.0` the quotient `one/3.0` is computed at run time and
`f_form(one/3.0, 2, 10)` prints `0.3333333430`.

`e_form`, `f_form` and `g_form` take their digits from `_unparse_real`, which
scales the number into [0.1, 1) with repeated single-precision divisions or
multiplications by 10 and prints 9 digits of the result. Digits beyond the 7th
are therefore not those of the exact value.

**`mantissa` and `exponent`.** `real$mantissa(0.0)` never returned in PCLU:
it set the result but went on into the loop that scales the value into
[1, 10). For an infinity both operations looped forever. Patched in all three
oracles: the mantissa of 0.0, an infinity or NaN is the value itself, and
`exponent` signals `undefined` for all of them, as it did for 0.0
(`tests/lib/lib_real_edges`).

**`e_form`, `f_form`, `g_form` of an infinity.** They hung: `_unparse_real`
scales its argument into [0.1, 1) with the same kind of loop. Patched in all
three oracles: for an infinity or NaN they give the text of `real$unparse`
(`inf`, `-inf`, `nan`, `-nan`); the field widths are still checked first.

**`real$parse` of an empty or blank string** returned an uninitialized float
(a different value from run to run): PCLU checked only for `sscanf` returning
0, but for such a string it returns EOF. Patched in all three oracles: anything
but one converted number signals `bad_format`. Otherwise `real$parse` still
accepts what `sscanf("%f")` accepts, a number followed by anything (`"3abc"`
gives 3.0); patch 0027 below changes that.

**Signals of `real` (patch 0027).** Several operations did not raise the
signals that the manual specifies. Patched in all three oracles
(`code/sysasm/Opt/real.c`; `tests/spec/real_signals`):

| Case | Unpatched | Patched, as the manual specifies |
|---|---|---|
| `real$r2i(1.0e20)` | the least `int`, no signal | `overflow` |
| `real$trunc(-1.0e20)` | the least `int` (only values above `maxint` were checked) | `overflow` |
| `(-8.0) ** 0.5` | `overflow` | `complex_result` |
| `0.0 ** -1.0` | `inf` | `zero_divide` |
| `real$exponent(1000.0)`, `real$mantissa(1000.0)` | 2 and 10.0 | 3 and 1.0 |
| `real$parse("1.5x")`, `" 1.5"`, `"inf"`, `"0x10"` | 1.5, 1.5, inf, 16.0 | `bad_format` |
| `real$parse("1e50")`, `real$parse("1e-50")` | inf, 0.0 | `overflow`, `underflow` |

`real$parse` now accepts a string only if all of it is a real: an optional
sign, digits with an optional point and fraction or a point and digits, and
an optional exponent (`e` or `E`, optional sign, digits); there are no blanks,
as in `int$parse`. The signal of `r2i` was misspelled `oveflow` in
`basic.types` (the compiler's specification of the built-in types, read at
start-up) and in `debug/libinfo.h`; it is `overflow` now.

## Random numbers

With the default seed, `random$next(1000000)` returns `379134`, then
`365477` on oracle32 and `oracle64-jon`. `oracle64-oclu` returns `120958`,
`107301`: its `random.c` keeps the generator state in 64-bit words and no
longer reproduces the original sequence. An implementation should follow
oracle32 bit for bit.

## Using PCLU by hand

The oracles live in `~/clu`; `ORACLES.txt` lists them. Each one is a
complete PCLU installation. To use one in a shell:

    export CLUHOME=~/clu/oracle32
    export PATH=$CLUHOME/exe:$PATH

`oracle64-oclu` also needs `HOME=~/clu/deps` and `~/clu/deps/bin` at the
front of `PATH`, as `scripts/pclu_run.sh` sets them. Without `CLUHOME`,
`pclu` stops with "Can't find basic.types". In file names, `pclu` replaces
`~CLU` with `$CLUHOME`; quote it, so that the shell leaves it alone.

**`pclu`** runs one session: its options are commands, executed in order,
and each command takes the file names that follow it. Commands can be
abbreviated (`-spec`, `-opt`, `-comp`); `pclu -help` lists them all. The ones
used here:

| Command | Effect |
|---|---|
| `-spec f ...` | enter the headings of the modules of `f.clu` or `f.spc` into the type library; bodies are ignored |
| `-merge f ...` | read the type library `f.lib` |
| `-dump f` | write the type library of the session to `f.lib` |
| `-opt` | optimize the code of the commands that follow |
| `-compile f ...` | check `f.clu` and compile it, through C and gcc, to `f.o` |
| `-check f ...` | check `f.clu` without compiling it |

The installation has three type libraries: `~CLU/lib/misc` (`bigint` and
other types), `~CLU/lib/useful` (`get_argv`, the bit operations `i_and`,
`i_shift`, ...) and `~CLU/lib/lowlev` (low-level routines such as `set_argv`
and `_local_time`). Their object code is in the runtime
library, so they need no object file at link time. `pclu` exits with status
255 if a file has errors; for a module it does not know it lists the
external references it could not resolve.

**`plink`** links object files with the runtime: `plink -opt -o prog a.o b.o`.
`-opt` selects the optimized runtime, `-debug` the one for the CLU debugger.

**One file.** `-spec` first, so that a module can use modules defined later
in the file (see "Compiling programs" for the libraries a program may need):

    pclu -spec prog -opt -compile prog
    plink -opt -o prog prog.o
    ./prog

**A library compiled once.** CLU word32 (`libraries/word32`) uses the bit
operations of `useful`. Compile it once, and dump the type library with its
interface:

    cd lib
    pclu -merge '~CLU/lib/useful' -spec word32 -dump word32 -opt -compile word32

This writes `word32.o` and `word32.lib`. A program that uses the library
reads the type library instead of the source, and links the object file:

    pclu -merge '~CLU/lib/useful' -merge lib/word32 -spec prog -opt -compile prog
    plink -opt -o prog lib/word32.o prog.o

The interface file that the JVM implementation writes (`clu --interface`,
`libraries/word32/word32.spc`) serves as well; `pclu` takes it with `-spec`:

    pclu -merge '~CLU/lib/useful' -spec lib/word32.spc prog -opt -compile prog

Nothing checks that `word32.o` was compiled against the interface the program
was compiled against (see "Programs of several units"): after a change of a
heading, dump the type library again and compile every unit that uses it.

**Everything in one session.** The scripts compile a program and its library
units together, so that they always agree:

    pclu -merge '~CLU/lib/useful' -spec word32 prog -opt -compile word32 prog
    plink -opt -o prog word32.o prog.o

**Two libraries.** CLU digest (`libraries/digest`) builds on CLU word32. List
both libraries before the program, in one session:

    pclu -merge '~CLU/lib/useful' -spec word32 digest prog -opt -compile word32 digest prog
    plink -opt -o prog word32.o digest.o prog.o

To compile the libraries once, compile them alone. A program then reads
their headings again with `-spec` and compiles only itself:

    pclu -merge '~CLU/lib/useful' -spec word32 digest -opt -compile word32 digest
    pclu -merge '~CLU/lib/useful' -spec word32 digest prog -opt -compile prog
    plink -opt -o prog word32.o digest.o prog.o

`-spec word32.spc digest.spc prog` takes the interface files instead of the
sources. A single dump holds both libraries:
`pclu -merge '~CLU/lib/useful' -spec word32 digest -dump digest -opt -compile
word32 digest` writes `digest.lib`, and a program compiles with
`pclu -merge '~CLU/lib/useful' -merge lib/digest -spec prog -opt -compile prog`
and links `lib/word32.o lib/digest.o prog.o`. A program that uses no
operation of `useful` itself compiles without `-merge '~CLU/lib/useful'`; the
libraries still need it.

The JVM implementation takes the same library as a source or as an interface:
`clu --lib libraries/word32/word32.clu prog.clu`, or
`clu --lib libraries/word32/word32.spc --check prog.clu`. It needs no
`-merge`: the types of `misc` and `useful` are part of its library.

All commands of this section were run with `oracle32`.

## Compiling programs

`pclu` needs extra flags for some programs. `run_corpus.py` and
`pclu_run.sh` try, in this order, and keep the first that links:

1. `pclu -opt -compile src`
2. `pclu -spec src -opt -compile src` (forward references between modules)
3. `pclu -merge ~CLU/lib/misc -spec src ...` (`bigint` and other library types)
4. `pclu -merge ~CLU/lib/misc -merge ~CLU/lib/useful -spec src ...` (`get_argv`, `log`, ...)
5. the same with `-merge ~CLU/lib/lowlev` as well (`set_argv`, `_local_time`)

Then `plink -opt -o prog src.o`. The flags each golden case needed are in its
`case.json`. Whether a program is correct is decided without the first step;
see "Compile-time checking".

`# include "name"` reads equates from another file. Without a directory the
file is looked up in the directory of the including file, and a name without a
suffix gets `.equ`. The file may contain only equates; they belong to the
file scope of the program. `pclu_run.sh` and `check_impl.py` copy the
`*.equ` files next to a test program into its work directory
(`tests/lib/lib_include`).

### Line ends

A source file may end its lines with CR LF. Outside comments PCLU always
took a carriage return for a blank, but in a comment it reported
`Illegal character in comment: ^M`, so such a file did not compile. Since
patch 0021 a carriage return directly before the newline ends the comment,
as a form feed there always did. A carriage return elsewhere in a comment,
also one at the end of a file without a final newline, is still an error
(`tests/spec/crlf_comments`, `tests/reject/syntax/comment_lone_cr.clu`,
`comment_cr_at_eof.clu`).

### Programs of several units

A program can be compiled from several files and linked from their object
files. `pclu_run_units.sh` compiles all units of a case in one session:
`pclu -spec a b src -opt -compile a b src`, then `plink -opt -o prog a.o b.o
src.o`. `-spec` first puts the headings of all units into the type library,
so the units can use each other in any order. What `oracle32` does
(`tests/units`, `tests/units-reject`):

- A unit is checked against the specifications of the modules it uses.
  Without them the compiler reports `specifications for X missing`.
- Top-level equates are local to their file. Two units can have equates with
  the same name, and a unit cannot use an equate of another one.
- Own variables of a parameterized routine exist once for each instantiation
  in the whole program, whichever unit uses it (`own_instances`).
- A parameterized routine can call itself with other parameters at every
  level of a recursion (`polymorphic_recursion`).
- A cluster of a unit can have the name of a library cluster such as
  `random`; the program gets the cluster of the unit (`hide_library_module`).
- A specification file (`.spc`) holds headings without bodies. A cluster in
  it needs a `rep` equate, for example `rep = any`; without one the compiler
  reports `REP undefined`.
- Not checked: two units that define the same module, also `start_up`
  (`duplicate_module`, `start_up_in_library`). Nothing is reported, and the
  order of the files decides which definition a caller gets.
- Not checked: whether a specification file agrees with the implementation
  (`interface_mismatch`), and whether an object file was compiled against the
  current heading of a module. A caller compiled against an old heading links
  and runs with wrong values.

The JVM implementation reports the three unchecked cases as errors.

## Compile-time checking

What PCLU rejects, found with the tests in `tests/reject*` and `tests/accept*`
and with a mutation campaign (below). An implementation should reject the same
programs, so that a program it accepts also compiles with PCLU.

**The verdict.** `scripts/pclu_verdict.py` decides whether PCLU accepts a
program: compile and link it with the steps of the ladder above that have
`-spec src`. The first step, without specifications, is left out: there PCLU
does not know the routines defined later in the file and skips some checks. A
procedure defined later and invoked by a `for` statement is compiled as if it
were an iterator, and the program crashes (segmentation fault); with `-spec src`
it is rejected ("invocation of non-iterator"). Every corpus program that
compiles also compiles with a step that has `-spec src`.

**Exceptions and exits** (`add_cond` in `cmpclu/cenv.clu`). Every exception
that an invocation can signal, and every `exit`, goes to the innermost `except`
statement around it that names it in a `when` arm; failing that, to the first
enclosing `others` arm or `resignal` statement.
- A `when` arm without variables catches only exceptions without values; one
  with variables needs as many as the exception has values, of the same types.
  `(*)` ignores the values. `failure` has one value, a string.
- An `exit` must be caught by a `when` arm of the same routine that declares
  its values (or none, if it has none). An `exit` caught by an `others` arm, by
  a `when` arm with `(*)` or by a `resignal` statement is an error.
- A resignaled exception must have the values of the signals clause.
- An exception named twice in one `except` statement, in one `resignal`
  statement or in one signals clause is an error.

**Local and external names** (`declare` and `lookup` in `cmpclu/cenv.clu`). In
one top-level module (a routine, or a cluster with all its operations) a name
cannot stand for a top-level routine, cluster or type in one place and for a
local name (variable, argument, equate, variable of a `for` statement or `when`
arm) in another:
- external use first, then a local declaration: "declaration of external 'f'
  used on line 3";
- a local declaration first, then, after its scope, an external use: "use of
  'f' outside scope of declaration".
The name of the module counts as used in its heading, so a routine cannot have
a variable with its own name. In a cluster the arguments of all operations count
as declared before the first body. Other modules are not affected.

**tagcase.** An `others` arm when every tag has an arm is an error ("others
arm not allowed - all selectors present"), as is a missing tag without `others`.

**Own variables.** The only warning of the checker: "no own variables
initialized?" when a routine or cluster has own variables and initializes none.
The program compiles.

**Constants.** The value of an equate is computed when compiling
(`cmpclu/eval1.clu`, `eval2.clu`). It may use literals, other equates, routines,
and the operations of `null`, `bool`, `int`, `real`, `char`, `string`,
`sequence`, `oneof` and `struct`, except those that work on other objects
(`from_to`, `chars`, `elements`, `s2ac`, `a2s`, `print`, `encode`, ...).
Anything else is an error: a variable, a parameter inside an expression, an
invocation of another routine or of an operation of another type, an `array`,
`record` or `variant` constructor, `up`, `down`, and an operation that signals
("invocation of 'int$add' evaluates to 'overflow' exception").

**Operators of constants.** In any expression, PCLU computes an operator (`+`,
`*`, `||`, `<`, `-x`, `~x`, ...) whose operands are literals, equates with a
value of a built-in type, or operators of constants themselves (`c_xsugar` in
`cmpclu/cexpr1.clu`). If it signals, the program is rejected:
`x: int := 2147483647 + 1` and `b: bool := 1 / 0 = 0` do not compile.
Explicit invocations (`int$add(2147483647, 1)`), element selection
(`"abc"[5]`) and operators with a variable operand are computed when the
program runs.

**A real constant out of range.** If a computed real is infinite or not a
number (`1.0e30 * 1.0e30`), PCLU writes `inf` or `nan` into the C code, and the
C compiler rejects it; the program does not compile. This is not patched. The
manual says that real operations signal `overflow`, which gives the same
verdict; the JVM implementation reports `overflow` for such a constant (at run
time it keeps PCLU's behavior: no exception, an infinite result).

**Error lines.** PCLU reports an error on the first line of the statement that
contains it, and a syntax error where the parser notices it. The cases in
`tests/reject*` mark the line of the wrong expression or of the missing word
with `% error`; `expected.tsv` has the line and message of PCLU's first error
for information.

**The mutation campaign.** `scripts/make_mutants.py` makes 20 variants of each
corpus program with one change each (an undefined or other name, a literal or
type of another kind, another operator, a missing or extra argument, a renamed
exception, a dropped returns or signals clause, a deleted keyword or line, ...),
4,900 in all; `scripts/run_verdicts.py` records PCLU's verdict for each. In
December 2026 the JVM implementation agreed on all of them, with `oracle32` and
with `oracle64-jon` (a 64-bit `int`).

**Random programs.** `scripts/make_random_programs.py` makes programs of 200
cases each; a case prints the value of a random expression over `int`, `bool`,
`string`, `char`, `real`, sequences and arrays, or the exception it signals.
Two sets of 100 programs (seed 1 with a 32-bit `int`, seed 2 with a 64-bit
`int`) found the PCLU faults described under "Reals", "Arrays" and "Integers"
(`mantissa`, `exponent`, `e_form`, `f_form`, `g_form`, `real$parse`, array
bounds, `int$parse`). With the patches, `oracle32` and `oracle64-jon` and the
JVM implementation agree on all 40,168 cases.

## Multiple assignment

The manual: in a multiple assignment all expressions on the right are
evaluated first; then the values are assigned. Unpatched, the compiler of all
three oracles stopped with `failure: bounds` on a multiple assignment in which
the value at position j (from 1) names the variable at position k, with
2 <= k <= j:

```
a, b, c := x, b, x      % b := b: the compiler failed
a, b, c := x, x, b      % c := b: failed
a, b, c := c, b, a      % b := b: failed
a, b, c := b, c, a      % accepted, and the rotation was right
f1, f2, d1, d2 := f, f1, d, d1      % d2 := d1: failed
```

`g_assn` (`cmpclu/gstmt.clu`) saved a variable that is read at a later
position in a temporary, but kept the temporaries in a list with one entry per
pair of positions and read that list per position. Patch 0019 saves every
value that is a variable assigned at an earlier position before the first
assignment. The C code of other assignments is unchanged; that of a swap or
rotation only gets a block of its own. `tests/spec/multi_assign` (from
`tests/spec/gen_massign_tests.py`) assigns every mapping of two, three and
four variables to values of the same variables and one more, and values that
are expressions, invocations, array elements and own variables.

## Libraries

`misc.lib` and `useful.lib` (`lib/Makefile`) only declare their modules; the
code is in `libpclu`. Most of it is written in CLU (`lib/clu/`), the rest in
C (`code/libasm/`, `code/sysasm/`). `tests/lib` and `tests/lib64` check them
(`scripts/make_lib_tests.py`); their expected output comes from `oracle32` and
`oracle64-jon`, as the manual does not describe these libraries. The bit
operations and hash routines are patched (see "Bit operations" below) and
also have conformance tests (`tests/spec*/int_bits`, `tests/spec*/hash`).

- `sqrt`, `exp` and `sin` were declared in `lib/etc.spc` but implemented
  nowhere in PCLU. The calls linked to the C library functions of the same
  name, which take and return a `double`: `sqrt(2.0)` returned
  `6.062385e+13`, and `exp(1.0)` failed with `failure: anyize`. `cos` and
  `tan` (`lib/clu/`) called `sin` and were wrong as well. The oracles are
  patched: `code/sysasm/Opt/math.c` implements all five; each result is
  computed in extended precision and rounded to the single-precision `real`.
  `sqrt` signals `complex_result` for a negative argument, `exp` signals
  `overflow` and `underflow` (not for `exp` of minus infinity, which is 0),
  `tan` signals `overflow`. `log` was correct already. `tests/lib/lib_math`
  shows the results bit for bit.
- `bigint$div` (and in some cases `bigint$mod`) gave wrong results. bigint
  keeps two's complement digits of base 2^28; for division the operands
  become base 2^14 magnitudes and the quotient and remainder are converted
  back. The conversion read those magnitudes as signed numbers (an odd number
  of digits got the sign of the top digit, and a top digit >= 2^27 made the
  number negative), and a divisor whose top base 2^14 digit was >= 2^13
  kept a leading zero digit that misled the long division:
  `1717156080320 / 10592` gave `-106317246` instead of `162118210`,
  `119712190 / -8192` gave `1771` instead of `-14613`. The oracles are
  patched (`lib/clu/bigint.clu`, `code/libclu/Opt/bigint.c` regenerated);
  `tests/spec/bigint_arith` (`gen_bigint_tests.py`) checks add, sub, mul,
  div and mod on 1500 random pairs against Python's integers. div and mod
  follow `int$div` and `int$mod`: x = q y + r with 0 <= r < |y|.
- `hash` and `hash_int` determine the order in which `table$elements` yields
  the pairs: bucket by bucket, newest pair first.
- `file_spec` (`sys/clu/file_spec.clu`), an older form of `file_name`,
  splits names with the same routines; `.hidden` has the suffix `hidden`
  and an empty name (`tests/lib/lib_file_spec`).
- `date_sub` (`lib/clu/dparse.clu`) had the leap-year test the wrong way
  round: February had 29 days in every year not divisible by 100, so one day
  before 1 March 2023 was 29 February 2023, and 2000 was no leap year. Patch
  0024 uses the Gregorian rule (`code/libclu/Opt/dparse.c` regenerated;
  `tests/spec/date_sub_leap`).
- `date_sub` checked the day against its month again only when months were
  subtracted; with years alone it returned at once, so one year before
  29 February 2024 was 29 February 2023. Patch 0028 runs the check for years
  too, so such a day moves into the next month (1 March 2023), as it already
  did for months (same regenerated file and spec case).
- `link_file` and `symlink_file` (`code/libasm/`) passed the CLU string
  objects of the names to `link(2)` and `symlink(2)` instead of their
  characters, so they always signaled `not_possible("No such file or
  directory")`. Patch 0025 passes the characters (`tests/spec/link_file`).
  The build flags `-Wno-int-conversion` had hidden the mistake. OpenCLU's
  `link_file` also tested the result of `link(2)` the wrong way round (it
  signaled `not_possible` when the link was made); its patch 0025 corrects
  that as well.
- `_local_time` (`lib/etc.spc`) is implemented in the runtime library, but
  `lib/Makefile` left it out of `lowlev.lib` and `useful.lib`, so no program
  that calls it compiled. Patch 0026 puts it into `lowlev.lib`
  (`tests/spec/local_time`). `set_argv` is in `lowlev.lib` only, not in
  `useful.lib`, so it also needs `-merge ~CLU/lib/lowlev`.
- `maybe[int]$make` fails for the least 32-bit integer, which `maybe` uses to
  represent `none` (also on the 64-bit builds).

- The Boehm collector may print warnings such as "Repeated allocation of
  very large block" to standard error when a program allocates large
  objects; whether it does depends on timing and memory, so two runs of the
  same program could differ in their standard error (seen with
  `oracle64-jon`). The oracles are patched: the runtime start-up installs
  `GC_ignore_warn_proc` after `gc_init` (`code/sysasm/Opt/util.c`).

## Bit operations

The bit operations of `useful.lib` (`lib/mint.spc`, `code/libasm/mint.c`)
are specified by little more than "low order bit is numbered 0". The original
C code was written for a 32-bit word and did not do what its own comments
describe:

- `i_get(i, start, cnt)` took `start + 1` bits instead of `cnt`:
  `i_get(4095, 7, 4)` was 255.
- `i_set(i, start, cnt, val)` signalled `bounds` unless `cnt > start` and then
  copied bits `start..cnt` of `val` into bits `0..cnt-start` of `i`.
- `i_first1` signalled `none` for every negative number.
- `i_shift` detected an overflow only by comparing with the operand, so
  `i_shift(5, 30)` returned 1073741824.
- Negative bit numbers were not rejected; `1 << -1` is `1 << 31` on x86.
- On the 64-bit builds all of them worked with 32-bit intermediate values and
  masks: `i_set1(2**40, 0, true)` was 1, `i_rotate` rotated 32 bits,
  `i_last1(2**40)` was 31.
- `hash` could return a negative number and crashed with SIGFPE for a size of
  -1 when the sum of a string was the most negative 32-bit value;
  `hash_int` returned negative numbers for a negative size.

Patch 0008 (0007 for oracle64-jon) replaces `mint.c`, `hash.c` and
`hash_int.c` in all three oracles with code for an `int` of W = 32 or 64 bits,
two's complement, bits numbered 0 (least significant) to W-1 (the sign bit).
Bit fields are given by their highest bit, as in the original bounds checks;
calls whose field starts at bit 0 (`start = cnt - 1`) return what they
returned before.

| Operation | Result |
|---|---|
| `i_and`, `i_or`, `i_xor`, `i_not` | bitwise (unchanged) |
| `i_shift(i, n)` | `n >= 0`: i * 2^n, `overflow` if that is not an `int`; `n < 0`: i / 2^-n rounded toward negative infinity (0 or -1 for -n >= W) |
| `i_rotate(i, n)` | the W bits of i rotated left by n mod W (right for negative n) |
| `i_get(i, start, cnt)` | bits `start-cnt+1 .. start` of i, shifted to bit 0 and padded with zeros (for `cnt = W` the bit pattern of i, which may be negative) |
| `i_set(i, start, cnt, val)` | i with bits `start-cnt+1 .. start` replaced by the low `cnt` bits of val; the other bits of val are ignored |
| `i_get`, `i_set` errors | `illegal_size` if `cnt <= 0`; `bounds` if `start` is not in 0..W-1 or `cnt > start + 1` |
| `i_get1(i, b)`, `i_set1(i, b, x)` | bit b of i; `bounds` if b is not in 0..W-1 |
| `i_first1(i)` | number of the highest 1 bit, W-1 for a negative i; `none` for 0 |
| `i_last1(i)` | number of the lowest 1 bit; `none` for 0 |
| `hash(s, n)` | the same mixing as before (characters as signed bytes, added in pairs in 32-bit arithmetic, the first of each pair shifted left by 16 bits), then \|sum\| mod \|n\|; 0 for n = 0. The same for both widths |
| `hash_int(i, n)` | i as an unsigned W-bit number mod \|n\|; 0 for n = 0 |

Only `i_shift` signals `overflow`, although most specifications list it.
`tests/spec/gen_bit_tests.py` generates conformance tests from this
description (`int_bits`, `hash`; `--bits 64` for `tests/spec64`). In
`oracle32`, the changes affect only the cases listed above. For a positive
size, `hash_int` returns what it returned before, and so does `hash` except
for a string whose sum is the most negative 32-bit value; the order of
`table$elements` is unchanged.

## Printing

`pstream` (`lib/clu/pstream.clu`) is a stream for printing structured
values: `start` opens a level, `pause` separates items, `stop` closes the
level. When a level is deeper than `max_depth` or has more than `max_width`
items, the rest is printed as `...`. `pstream$primary_output()` has both
limits at 4 and is not flat (a newline and the indentation at every pause).
The print operations of the built-in types are C (`code/sysasm/Opt/*.c`):

| Type | Form |
|---|---|
| `int`, `real`, `bool`, `null` | `-12`, as `real$unparse`, `true`, `nil` |
| `char`, `string` | `'a'`, `"a\n"`: escapes `\n \t \p \b \r \v`, `\^X` for other control characters, `\^?` for delete; with the eighth bit set, `\&` before a printable character and `\!X` otherwise; a string is cut after `16 * max_width + 4` characters |
| `array` | `[low: a, b]`, `[low..high: a, b, ...]` from `max_width` elements on |
| `sequence` | `[a, b]` |
| `record`, `struct` | `{a: 1, b: 2}`, fields in alphabetical order |
| `oneof`, `variant` | `<tag: value>` |

The `\&` and `\!` forms are output only; the compiler does not read them.
The primary streams are named `/dev/p` (input and output) and `/dev/e`
(error output); `stream$print` shows the name.

Patch 0009 corrects two faults: `int$print` negated the int in a signed
`long`, which overflows for the least int (-2147483648 printed as
`-./,),(-*,(`), and `variant$print` closed a variant that is too deep to
print with `<` instead of `>` (`<...<`). A `pstream$stop` without a
matching `start` fails with `failure: bounds`; that is left as it is.
`tests/lib/lib_print` and `tests/lib64/lib64_print` check printing.

## The type any

An object of type `any` remembers the type of the value it was made from;
`force[t]` returns the value if that type is `t` and signals `wrong_type`
otherwise. The test `tests/spec/any_force` (all three oracles) shows:

- Types are compared as types, not as text: `force[record[y, x: int]]`
  accepts a `pt = record[x, y: int]`. A `struct` is not a `record` with the
  same fields, and an abstract type is not its representation.
- `force` returns the object itself, not a copy; `force[any]` is the identity;
  `force[t]` is a procedure object of type
  `proctype (any) returns (t) signals (wrong_type)`.
- Values become `any` in assignments, as arguments and results, as values of
  exceptions and yields, and as elements and fields of arrays, sequences and
  records of `any`.
- The variable of a `when` arm or of a tag arm must have exactly the type of the
  value: a variable of type `any` does not take an `int`, and PCLU rejects the
  program ("value assigned to 'v' by exception 'foo' of wrong type", "value for
  tag 'a' of wrong type"; `tests/reject/signals/handler_any_type.clu`,
  `tests/reject/tagcase/tag_any_type.clu`).

Unpatched, three conversions to `any` that the language allows did not work
in PCLU:
- a multiple assignment from an invocation to variables of type `any`, as in
  `i, s: any := pair()`: the program crashed (segmentation fault);
- the variables of a `for` statement of type `any` for values of another type,
  as in `for i: any in int$from_to(1, 3)`: the program crashed;
- a value of a type parameter converted to `any`, as in
  `wrap = proc [t: type] (v: t) returns (any)`: the program did not link
  (undefined reference to `t_ops`).

The checker records the variables of the first two cases (`anys`), but the
code generator only logged `TIME to fix ANYS` for them, so the variables kept
the raw values. For the third, `g_anyize` (`cmpclu/gexpr.clu`) looked for the
type parameter in the expression instead of its type and referred to a global
`t_ops` instead of the one of the instance. Patch 0020 converts in all three
places (in a `for` statement at the start of every pass of the body) and no
longer logs `test_pb: force: others` for `force[any]`. `tests/spec/any_force`
covers these cases as well: declarations and old and own variables, `for`
statements over built-in and user iterators with one and two variables, and
values of type parameters in procedures, cluster operations and iterators.

**Integer literals (patch 0029).** The code generator writes an `int` that is
an argument of a call as `CLU_n` (`g_int_const`, `cmpclu/gexpr.clu`), but the
run-time headers define `CLU_n` only for small values. Unpatched, an integer
literal converted to `any` directly (`x: any := 80`, `array[any]$[100]`,
`r${v: 80}`) and a large actual parameter (`times[100](3)`, `counter[1000]`)
gave C code that did not compile (`'CLU_80' undeclared`); a negative literal
gave `CLU_-1`, read as `CLU_ - 1`. Literals that come from a variable or an
expression were not affected. The patch writes every other `int` as
`((CLUREF){.num = n})`, the form in which the headers define the `CLU_n`
themselves; oracle64-oclu has had the same correction since OpenCLU's commit
8388319. `tests/spec/int_literal_args` and `tests/spec64/int_literal_args`
cover literals from -7 to 2147483647 as values of type `any`, in arrays and
records, and as actual parameters of a procedure and a cluster.

A negative actual parameter (`times[-2](3)`, `box[-3]`) still does not
compile on any of the three oracles: the compiler builds the C names of the
instance from the value (`times_of_-2_ops`).

## Binary streams

`istream` (`lib/clu/istream.clu`) writes and reads the values that the
`encode` and `decode` operations of the types produce and consume. Patch 0010
fixes the format and makes it the same on every `int` width:

- The file is a sequence of 8-byte words, least significant byte first. An
  `int` is one word in two's complement. Where `int` has 32 bits, a word is
  written as the int and its sign extension; reading a word that is not a
  32-bit int signals `not_possible("bad format")`. A word the file ends in the
  middle of is not there (`end_of_file`).
- A string is its size, as an int, then its bytes, then zero bytes up to the
  end of the word.
- `null`, `bool` and `char` are the ints 0, 0/1 and 0..255; a `real` is the
  32-bit pattern of the single precision value as a signed int.
- An array is its low bound, its size and the elements; a sequence its size
  and the elements; a record or struct the number of fields and the fields in
  alphabetical order; a oneof or variant the number of the tag (1 for the
  alphabetically first) and the value. `date` is six ints (day, month, year,
  hour, minute, second); `time`, `file_name` and `file_spec` are their
  unparsed strings; `bigint` is its representation, an array of ints.

Before the patch, `istream.clu` assumed 8-byte elements in its `_wordvec`
buffer, which has 4-byte elements on a 32-bit build: strings came back
garbled, and files had junk at the end. `istream.clu` now asks `_cluref_size`
for the element size; `code/libclu/Opt/istream.c` is generated from it with
the patched compiler (`pclu -merge ~CLU/lib/lowlev -cfiles true -opt -compile
istream`). The patch also corrects `encode`/`decode` in `code/sysasm/Opt/`:
`real` wrote whatever the upper half of the word held on a 64-bit build; a
negative char, a negative size, a record or struct with the wrong number of
fields and a oneof or variant tag out of range now signal
`not_possible("bad format")` (they were accepted, failed, or crashed);
`oneof` and `variant` turned errors on the tag into success, and `sequence`
and `struct` did not pass on `end_of_file`. `decode` learns the number of
fields from a null entry that `new_selector.c` now puts at the end of the
table of field operations. As before, what an istream holds in its buffer is
lost if the program ends without closing it. The compiler's interface of
`istream` is in `cmp/basic.types`; there `set_date` takes the istream as its
only argument, and it always signals `not_possible("cannot set date")`.
`tests/lib/lib_istream` and `tests/lib64/lib_istream` check the format byte
for byte, round trips across buffer boundaries, and bad data.

## String streams

`stream$create_input(s)` makes a stream that reads the characters of `s`; if
`s` is nonempty and does not end with a newline, the stream has one more,
added newline (manual III.5). `getc`, `gets` and `getbuf` return it and copy
it to the scripts of the stream (`add_script`), like every character they
read. `getl` consumed it as the end of the last line, but returned before the
code that copies the line end to the scripts: after `getl` on
`create_input("ab")` a script held `ab`, after three `getc` it held `ab` and
the newline. Patch 0022 makes `getl` copy it too; `code/sysclu/Opt/stream.c`
is regenerated from `sys/clu/stream.clu` with the patched compiler
(`pclu -merge ~CLU/lib/lowlev -cfiles true -opt -compile stream`).
`tests/spec/string_input` checks the added newline and the scripts,
`tests/lib/lib_streams` the scripts of a string stream read with `getl`.

`gets` with terminators that do not include a newline reads to the end of the
stream and returns the rest with the added newline. It appended a newline
whether or not one had been added: `gets(create_input("a\nb\n"), "x")` gave
`"a\nb\n\n"`. Patch 0023 appends it only if `create_input` added one
(`stream.c` regenerated again; `tests/spec/string_gets_end`).

## Arrays

`array$trim(a, lb, size)` gives `a` the low bound `lb` and the size
`min(size, high(a) - lb + 1)`, removing elements at both ends; it signals
`bounds` if `lb < low(a)` or `lb > high(a) + 1`, and `negative_size` if
`size < 0` (bounds first if both apply). PCLU only set the low bound and kept
the elements at the front, and it signalled `bounds` for a size above the
current one. Library code that relies on `trim` was affected:
`bigint$unparse` returned the number with leading blanks, which Rosetta
programs remove themselves. Patch 0011 implements the definition;
`tests/spec/array_trim` (from `tests/spec/gen_array_tests.py`) checks it.
In OpenCLU, `string$ac2s` lost the end of an array whose elements do not
start at the beginning of its store (after `reml`, and after the corrected
`trim`); its patch 0011 corrects that as well.

**Bounds stay ints.** The manual (II.7): "For any array, Low, High, and Size
must be legal integers. Any attempts to create or modify an array in violation
of this rule results in a failure exception." PCLU checked this only partly:
the checks in `create`, `predict` and `set_low` were commented out, `addh`, the
constructor and `fill` let the high bound wrap around (`array[int]$[2147483647:
1, 2]` had the high bound -2147483648), and `fill` failed whenever
`low + size` exceeded maxint/2, also for legal arrays. Patched in all three
oracles: the constructor with a low bound, `fill`, `fill_copy`, `set_low`,
`addh` and `addl` signal `failure("array bounds overflow")` when a non-empty
array would get a high bound (or, for `addl`, a low bound) outside the int
range, and leave the array unchanged. `create` and `predict` accept any low
bound, because the compiler builds a constructor with a low bound from
`create(low)` and `addh`. The high bound of an empty array whose low bound is
the least int, leastint - 1, wraps around to maxint (`high` is compiled
inline). `tests/lib/lib_array_bounds`, `tests/lib64/lib64_array_bounds`.

## Equates

The equates of a routine or cluster body must come before its statements;
PCLU rejects an equate after a statement ("use of = instead of :=").

## Sources of nondeterminism

Excluded from the golden files: `now()`, seeding `random` from the clock,
`_get_runtime`, `get_argv`, and reading `primary_input`. Hash values that are
derived from object addresses can change between runs as well; every golden
case was therefore run twice.

## Performance

`bigint` arithmetic is slow on oracle32; `5**4**3**2` does not finish within
180 s, while `oracle64-jon` computes it. A few golden cases take more than
30 s on oracle32 (marked `slow` in `golden/index.tsv`).
