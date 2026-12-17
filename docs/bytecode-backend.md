# Bytecode back end

The bytecode back end translates checked CLU programs to JVM class files
(JDK 25 or later). It is the default of the command line, and
it runs every golden case and every conformance test. The tree-walking
interpreter stays as a second implementation for comparison
(`--backend=interp`).

This document describes the back end as it is, and why it is built that way.
The reasons rest on prototype measurements made before the implementation
(appendix A) and on measurements of the generated code (section 13). Still open
are the debugger (section 11) and an AOT cache for the start
(section 12).

The goals, in order:

1. The same observable behavior as the interpreter and the reference
   implementation, on every golden case, with `int` of 32 and of 64 bits.
2. Fast code after warm-up. Generated code is shaped so that HotSpot's C2
   compiles and inlines it well.
3. Room for a debugger (DAP) and the language server, without a second code
   generator.
4. The separate compilation model of `docs/separate-compilation.md`.

## 1. Constraints

**HotSpot.**
- A method with more than 8000 bytes of bytecode is never JIT-compiled
  (`HugeMethodLimit`); it runs in the bytecode interpreter for the life of the
  program.
- C2 inlines a hot callee up to 325 bytes (`FreqInlineSize`), any callee up to
  35 bytes (`MaxInlineSize`).
- Type profiles are kept per bytecode, not per caller. A call site in a shared
  helper sees the receivers of all its callers, and more than two receiver
  classes make it megamorphic: a virtual call that is never inlined.
- C2 optimizes only reducible loops; a loop with two entries was 2x slower
  (A.1). It takes a loop as counted only in the shape of a Java `for` loop
  (section 8).
- An exception that crosses a frame that is not inlined is expensive: about
  55 ns for one frame, 150 ns for three (A.2).

**CLU.**
- `int` has 32 bits in the reference language; `--int-bits=64` selects 64. The
  width is fixed at compile time and recorded with every compiled unit.
- `real` is IEEE single precision and does not signal, as in the reference
  implementation.
- There are no nested routines and no closures. Procedure values denote
  top-level routines or cluster operations, possibly instantiated.
- A program is single-threaded.
- Every routine lists its exceptions. An exception that a caller does not
  handle becomes `failure` in the caller.
- Iterators are invoked only by `for` statements, whose body may leave the
  loop with `break`, `return`, `exit` or an exception.
- Parameterized modules can be instantiated without bound (polymorphic
  recursion), so instances are created at run time.

**Lessons from earlier compilers to the JVM** (for Algol 68, Algol Z and
Modula-3), all adopted here:
- Measure method sizes, never estimate them (section 9).
- No megamorphic call sites on hot paths: one class per routine value instead
  of a shared class around a `MethodHandle` (69 ns to 3 ns per call in the
  Algol 68 compiler), and checks inline instead of in shared helpers.
- Overflow checks with the `Math.*Exact` intrinsics.
- Counted loops in the canonical shape, so that C2 removes range checks and
  unrolls.
- Stackless exceptions, and few of them across frames.
- A lean start: no lambdas, no `invokedynamic` string concatenation and no
  reflection on the startup path.
- One front end for compiler, debugger and language server.

## 2. Pipeline

```
source ─ Lexer/Parser ─ Sema ─ Lower (IR) ─ Counters, IrVerifier ─ Gen ─ size check, cutting ─ CluLoader
```

- **Front end:** shared with the interpreter and the language server.
  `org.clu.sema.Analysis` gives symbols, types, denotations and resolved
  operations for every node.
- **IR (`org.clu.ir`):** a typed tree of records (`Ir.java`), made by
  `Lower.java` for one routine instance with all type parameters bound. Names
  are variables or routine references, operations are bound to their cluster,
  and the operations of the basic types and the common operations of arrays,
  records and oneofs are nodes of their own (`Ir.Prim`, `Ir.Agg`). Operators on
  `int` and `real` constants are computed here. Every node carries an `Origin`
  (source and span).
- **Passes:** `Counters` finds the increments of loop counters that cannot
  overflow (section 8); `IrVerifier` checks the invariants of the tree.
  `Generics` writes the IR of the generic operations of the library
  (section 10), `RuntimeCalls` maps library operations to runtime methods.
- **Gen (`org.clu.jvm`):** writes class files with `java.lang.classfile`.
- **Cuts:** measures every method and cuts those above the limit (section 9).
- **CluLoader:** defines the classes when the JVM first needs them
  (section 5).

There is no IR interpreter: the tree-walking interpreter and the reference
implementation are the oracles. The intermediate form of a compiled unit is its
source (section 5), so the runtime includes the front end.

## 3. Values

| CLU | JVM |
|---|---|
| `int` | `int` with 32 bits, `long` with 64 |
| `bool` | `boolean` |
| `char` | `char`, values 0–255 |
| `real` | `float` |
| `null` | `CluNull.NIL` |
| `string` | `java.lang.String` (Latin-1, one byte per character in the JVM) |
| `array[t]`, `sequence[t]` | `CluArray`, `CluSeq`: elements as `long` when `t` is `int`, `bool`, `char` or `real`, as objects otherwise |
| `record`, `struct` | `CluRecord`, fields boxed |
| `oneof`, `variant` | `CluOneof` |
| cluster type | its rep; `up`, `down` and `cvt` generate no code |
| `any` | `CluAny`: the value, boxed, and the canonical text of its type (`ir/TypeKeys.java`) |
| proctype, itertype | an interface per list of argument and result kinds (section 4) |

- The aggregate classes are the ones of the interpreter, and the runtime
  methods that both back ends call work on them: each library operation has
  one implementation. The design first planned typed classes (`ArrayI` to
  `ArrayO`, layout classes per record shape, plain Java arrays for sequences).
  The performance work did not ask for them: a transcript of the slowest
  benchmark that reached its data through `CluRecord` was as fast as one with
  plain fields. They remain possible.
- The type text of `any` names a type completely, so two `any` values have the
  same type exactly when their texts are equal, also across units compiled
  separately. `force[t]` compares the texts and signals `wrong_type`.
- **Uninitialized variables.** The verifier demands that every local is
  assigned before use, so every variable starts with a value. A variable of a
  primitive kind (`int`, `bool`, `char`, `real`, or a cluster represented by
  one) starts as zero, as in PCLU. A variable of a reference kind that is
  declared without a value (`x: T`, or an own variable without `:=`) starts as
  Java `null`, and every read checks it and signals
  `failure("uninitialized variable")` (`Ir.Var.checked`); the interpreter
  checks the same variables. A declaration generates no code
  (`Ir.Declare`), so a variable declared in a loop keeps its value from one
  iteration to the next.

## 4. Routines and calls

- **A routine instance is a class with one public static method** named after
  the routine, with typed parameters and a typed result. Calls to known
  routines are `invokestatic`. Almost every call in CLU is to a known routine,
  because there are no closures and operations are bound statically.
- **Several results:** the first is the result of the method, the others go to
  the static fields `r1`, ... of the callee's class, which the caller reads
  right after the call. A program is single-threaded and the fields are read
  before any other call, so recursion is safe. This allocates nothing; a result
  object cost twice the time when the callee was not inlined (A.4).
- **Own variables** live in a class of their own, the home of the variables:
  one per routine instance that declares own variables and one per cluster
  instance whose cluster does. A home has a static field per variable, the
  flag `ready` and the method `init`, which first calls `init` of the cluster's
  home. A routine starts with `if (!ready) init()`, so the order is the
  interpreter's: cluster first, then routine. A separate class is needed
  because an iterator has no class that all its copies share (section 6) and a
  cluster instance has no class at all. An exception in an initialization that
  is not handled there becomes a failure.
- **Routine values:** every routine used as a value, written in CLU or
  implemented in Java (`int$add`, `array[int]$elements`), gets a final class
  with one object in `INSTANCE`. It implements the interface of its kinds:
  `call(args)` returns the result, or an array of the results if there are
  several; `iter(args, body)` runs a loop body and returns its status
  (section 6). Its method comes from a small wrapper routine that the lowering
  makes where the value is written. Each call site through a value keeps its
  own profile and sees only the routines that reach it, so it stays mono- or
  bimorphic where the program allows; a single class around a `MethodHandle`
  was 20x slower in the Algol 68 compiler. Since there is one object per
  routine, `proctype$equal` (identity) needs nothing special.

## 5. Classes, keys and the class loader

**Keys.** Every generated class is in the package `clu.i`. Its key names it
completely, and its first letters tell its kind:

| Key | Class |
|---|---|
| `u.<instance>`, `l.<instance>` | routine instance of the program or of the library |
| `b.<instance>#<n>` | body of the `n`th for statement over an iterator in an instance |
| `c.<iterator>\|<body>` | iterator instance specialized to one body class |
| `y.<kinds>` | abstract base class of bodies that take values of these kinds |
| `o.<instance or cluster instance>` | home of own variables |
| `v.<instance>`, `v.j.<operation>` | routine value of a routine written in CLU or implemented in Java |
| `p.p.<kinds>.<kinds>`, `p.i.<kinds>.<kinds>` | interface of procedure or iterator values |
| `g.<type>$<operation>` | generic operation for one type (section 10) |

Besides these, each program has `clu.Sig` (the pending exception, section 7)
and `clu.Env` (its `World`, section 10).

- An instance key holds the cluster with its actual parameters and the routine
  with its own, as in `u.stack[int]$push` or `l.table[string,int]$lookup`. In
  type arguments a cluster of the program carries a `@` before its name, so a
  program cluster that hides a library cluster gives a different key.
- The class name is the key with every character other than `a`–`z`, `0`–`9`
  and `_` escaped (`^x` for an upper-case letter, `$hh` for other characters).
  The mapping is injective and safe on file systems that ignore case. A name
  longer than 200 characters is replaced by a 128-bit hash of the key; a
  collision stops with an internal error.
- **One class per routine instance**, not one per unit: instances are created
  when first invoked, and a JVM class cannot grow later.

**Loader.** One `CluLoader` defines all classes of a program. It takes a class
from the compiled units and the bundled library if one has it, and otherwise
generates it from its key when the JVM first resolves the name. Consequences:
- Calls into instances are plain `invokestatic`, linked lazily by the JVM.
  Polymorphic recursion works, because a name is resolved only when its call
  first runs.
- There is one instance per key in a program, which gives one set of own
  variables and one type identity, as CLU requires.
- Inside an instance the type parameters are constants. Operations required by
  `where` clauses are direct calls.
- JDK 25's AOT cache holds only classes of the built-in loaders, so it can hold
  the runtime and the generator but no program classes (section 12).

Before the program starts, the instances reachable from `start_up` are lowered
and checked, so a construct the back end cannot translate is reported before
the program writes anything.

**Compiled units.** `clu --compile OUT units...` translates units ahead of time
to a directory or a jar (`Units`, `CompiledSet`, `CompiledUnit`); a program
runs with them as `--lib OUT`, or is one of them (`clu OUT.jar`).
- **Every class can be made from its key** (`KeyReader`), except routine
  values, which are compiled with every unit that makes one. The test mode
  `-Dclu.jvm.decode=true` makes every class from its key; all golden cases pass
  in it (`-jvm-keys`).
- **Two realms** (`Realm`). The front realm has the units given as source and
  only the interfaces of the compiled units; it checks the program and
  translates its own units. The full realm analyzes the sources of all units,
  and is made only when a class of a compiled unit is missing: an instance of
  one of its parameterized modules for a type of another unit, or a copy of one
  of its iterators for a loop of another unit. The realms meet only in class
  names, and a name means the same code in both.
- **Interfaces with representations.** Code compiled against an interface
  passes cluster values in the form of their representation, so the stored
  interface has `rep = <type>`, and its hash covers it.
- **What a set holds:** the classes whose code belongs to its units, and the
  classes made only of the types they name. Instances of the modules of other
  units are left to those units, so a change to the body of a unit requires
  compiling only that unit again.
- **Layout:** the classes under `clu/i/`, and for each unit in
  `META-INF/clu/UNIT/` its interface, its source and include files, and
  `unit.properties` (width of `int`, the version of the generated code and a
  hash of the library, the hash of the interface and those of the units it
  uses). Plain files instead of class-file attributes, so that tools can read
  them.
- **Linking** rejects units of another width or version, two units with one
  name, two programs, a missing unit and a unit compiled against another
  interface of a unit it uses, each with a message that names the unit to
  compile again.
- **No serialized IR.** The design first planned the IR as a binary
  intermediate form in a class-file attribute. The source analyzed again does
  the same with no format to version.

**The library compiled at build time.** The library modules written in CLU
(`bigint`, `date`, `file_name`, `file_spec` and the parts of PCLU's `misc.lib`
and `useful.lib`) are compiled units that every program uses
(`BundledLibrary`):
- The build (phase `process-classes`) writes below `org/clu/lib/bundled/` the
  interface of each module, with its representations, and for each width of
  `int` the classes of the modules without parameters and every class they need
  (210 per width). `library.properties` records the hash of the library sources
  and the version of the generated code; stale classes are not used.
- `Library.front()` analyzes `builtin.spc` and these interfaces; on the JVM a
  program is checked against them and takes the classes. The full library is
  analyzed only if a program needs a class the build did not compile, such as
  `quicksort[point]`; of about 400 golden cases one does. Checking against the
  front instead of the sources brought hello world from 478 to 357 ms.
- `BundledLibraryTest` checks that the build is current and that more than 400
  programs get the same diagnostics with either form of the library.

## 6. Iterators

**Decision:**
- Built-in iterators (`int$from_to`, `int$from_to_by`, `array$elements`,
  `array$indexes`, `sequence$elements`, `string$chars`) become inline loops
  (section 8).
- A user iterator becomes a static method that calls the loop body, and the
  body is an object of a class generated for each `for` statement.
- The iterator is copied for each `for` statement, with the exact body class as
  its parameter type. Every `yield` then sees one receiver class, and C2 can
  inline the body into the iterator and the iterator into the loop.

**Why:** the prototype (A.1) compared generators, callbacks through one shared
iterator method and callbacks into a copy per loop. A generator allocates one
object per level of a recursive iterator (20x slower on a tree); a shared
callback becomes megamorphic as soon as three loops use the iterator (4x
slower); the copied callback stays within 1.05–1.3 of an inlined loop in both
shapes.

**How:**
- A body class (`b.`) extends the base class of its yielded kinds (`y.`),
  which declares `yield`; the copy of the iterator (`c.`) has one static method
  that takes the arguments and the body and returns a status. The loader
  creates both when the statement first runs.
- `yield` returns 0 to go on, or a status: `break`; `return` (values in the
  fields `rv0`, ...); an exception that left the body (in `sig`, thrown again at
  the for statement, so the handlers of the iterator never see it); `signal` of
  the routine; or a status of an outer body to pass on (in `ps`). An iterator
  returns at once on any status other than 0. Leaving a loop never throws.
- Only the arguments and the variables used both inside and outside the body
  are fields of the body object; the routine copies them in before the call and
  back after it, also when the iterator throws.
- A body inside an iterator that yields holds the body of the iterator's own
  loop in the field `up`. A for statement whose body only passes its values on,
  as in `for x: t in walk(left) do yield(x) end`, hands the iterator's own body
  to the inner iterator, so a recursive iterator needs no further classes.
- **No inlining of iterators.** It was planned for small iterators, but
  measured on whole programs a flat iterator was even faster than the same loop
  written with `while` (6.9 against 8.8 s for 200 million iterations), and a
  recursive tree iterator within 4 % of a hand-written recursive procedure.
- **One body class per for statement** costs about 0.65 ms for its two classes;
  sharing a class per routine would save less, so it is not done.

## 7. Signals and failure

**Why not exceptions everywhere:** a Java exception is cheap only when C2
inlines the callee and turns the throw into a jump. Across one frame that is
not inlined it cost 60 ns, against 2.3 ns for a status test after the call
(A.2). CLU programs use signals for ordinary control flow (`not_found`,
`bounds`, `bad_format`), so the cost matters.

**The ABI:**
- A routine with an empty signal list has nothing to check at its call sites;
  most routines are of this kind.
- `signal` puts a `CluSignal` (stackless, with the name and the values) into
  the static field `pending` of the program's class `clu.Sig` and returns a
  zero value. After invoking a routine that can signal, the caller tests
  `pending` (`getstatic`, `ifnonnull`); if it is set, it clears it and throws
  it. The signals of a routine are known from its type, also for procedure
  values and across compiled units.
- Inside a method the exception travels as a thrown `CluSignal` to the
  handler of the innermost `except` or `resignal` around it, through the
  exception table. Throw and handler are in the same method, so C2 compiles the
  throw as a jump. `exit` throws the same way. The handler compares the name
  with the names of its arms.
- What no handler of a routine handles reaches the handler around the whole
  body, which turns it into `failure(name)`; a failure passes on as it is.
- Operations of the runtime throw their exceptions as `CluSignal`: the runtime
  is shared by all programs and keeps no state. Small ones are inlined by C2,
  which makes their throw a jump as well.
- The object is allocated only on the path of a signal. Measured on a whole
  program: about 11 ns per handled signal.
- A `StackOverflowError` becomes `failure("stack overflow")` in the routine
  where it happens. The program runs on a thread with a 1 GiB stack.

**Overflow:** addition, subtraction and multiplication of `int` use the
`*Exact` intrinsics of the width; each routine, `except` and `resignal` has one
handler for `ArithmeticException` that turns it into `overflow`. This cost
2–6 % on `int` and up to 25 % on `long`, against about 50 % for a test with xor
and 2x for widening to `long` (A.3). `div` and `mod` test the divisor for zero
and the pair `MIN / -1` explicitly; by a positive constant they are a shift, a
mask or `Math.floorDiv` without a call. `real` arithmetic does not signal and
needs no checks.

## 8. Loops, arrays and checks

- **Counted loops.** `for i: int in int$from_to(a, b)` becomes a counter whose
  back edge goes to the test `i <= b` at the top, as in a Java `for` loop. The
  loop leaves before the increment when `i = b`, so the counter cannot overflow
  even when `b` is the largest `int`. With the back edge after the test (the
  first form) C2 did not take the loop as counted, and the slowest benchmark
  went from 50 s to 28 s when it changed.
- **Counters without overflow checks.** C2 turns an unchecked increment under
  a hard-to-predict condition into a conditional move, but keeps the branch of
  a checked one (a Java model: 11 s against 22 s). `org.clu.ir.Counters` finds
  the increments `c := c + 1` that cannot overflow: the counter gets a constant
  right before a loop with a known bound on its iterations, and every
  assignment to it in the body is such an increment, at most one on a path, none
  in a nested loop. `CounterTest` covers 23 shapes, among them counters that do
  overflow.
- **Array access.** One unsigned comparison of `i - low` with the size checks
  both bounds, because the high bound of every array fits in `int`. With 32-bit
  `int` the index stays an `int` (`fetchL32`, `storeL32`, ...), which the JIT
  compiler handles better than a `long`.
- **Element loops.** `array$elements` and `array$indexes` fix the low bound and
  the size when the loop starts; `elements` checks each fetch against the
  current bounds and ends in `failure` if the body shrank the array, as the
  interpreter does.
- **Strings.** `string$fetch` is `charAt` with a bounds check;
  `string$chars` is a counted loop over the length.
- **Inline size of the runtime.** Runtime methods on the hot path stay within
  35 bytes, so HotSpot inlines them at every call site whatever the profile;
  their rare cases (throws, a divisor of zero or below) are methods of their
  own. `InlineSizeTest` keeps them within the limit.

## 9. Method size

**Rule.** No generated method has more than 8000 bytes of code; the loader
checks every class. The generator measures, it does not estimate: earlier
compilers found estimates from tree sizes off by more than a factor of 10.
`Cuts` plans the cuts, `Gen` writes the parts.

- **Round 1:** generate the class, parse it back with the ClassFile API and
  read the size of every method. If all fit, that is the result.
- **Later rounds** (at most 12): generate again with a mark around every
  statement (a local-variable entry `$cut<n>` whose range is the statement's
  code), which gives the size of every statement and of every run of
  neighbouring statements. For every method above 8000 bytes, plan cuts down to
  a budget of 7000 bytes: runs of statements of a block, preferring candidates
  in fewer loops, then the smallest that removes the rest of the excess.
  Generate again and check.
- **Above 64 KiB** the ClassFile API cannot build the method, so nothing can be
  measured. The first round then cuts by a guess (about 4 bytes per IR node),
  and the rounds above correct it.
- A method that is too large and has nothing to cut (one statement of more than
  7000 bytes without statements inside) is reported, and the program runs on
  the interpreter.
- **A part** is a private static method `part$i` of the same class with the
  type `([J[Ljava/lang/Object;)I`. Its variables travel in two holders, an
  array of longs for the primitive kinds and an array of objects, so every part
  has the same type and there is no limit on the number of variables. Every way
  out puts the assigned variables back, and the part returns a status:
  completed, return, `signal failure`, the end of `yield` of a body class,
  `break` or `continue`. Signals need no handlers in parts, because of the
  status ABI.
- **Large constants** (displays of 128 elements or more, all constants) are
  encoded in string constants and decoded by `org.clu.rt.Displays`.
- **Not done:** moving loops of code that runs once (`start_up`,
  initializations) into methods of their own, so that C2 compiles them with a
  profile. A loop in a method that runs once still runs through on-stack
  replacement, so the gain is doubtful.
- **Testing:** `MethodSizeTest` generates programs far beyond the limit, and
  `-Dclu.cut=every` puts every statement into a method of its own;
  `GoldenTest` runs the golden sets so (`-jvm-cut`).

## 10. Runtime and the state of a program

- **Shared runtime.** The classes of `org.clu.rt` are shared by every program
  in a JVM and hold no mutable static state. What belongs to one program lives
  in its generated classes (result fields, own variables, `clu.Sig`) or in its
  `World`: the standard streams, the open files, the command line, the working
  directory and the generator of `random`. A runtime method with a parameter
  of type `World` gets the field `world` of the program's class `clu.Env`. This
  lets `GoldenTest` run several programs in one JVM at the same time, and keeps
  the runtime eligible for the AOT cache.
- **Basic operations** (`Ir.Prim`) of `int`, `bool`, `char`, `real` and
  `string`, and the output operations of `stream`, are inline code or calls of
  typed static methods (`Ints.div32`, `Reals.power`, `Strings.fetch`, ...). The
  interpreter calls the same methods.
- **Library operations** that need no operation of a type parameter are static
  methods of the runtime (`ArrayOps`, `SeqOps`, `Strings`, `Streams`, `Bits`,
  `Reals`, `Sys`), invoked through `Ir.CallStatic` (`ir/RuntimeCalls.java` has
  the table). A method with several results returns a `long[]`.
- **Generic operations** (`equal`, `similar`, `similar1`, `copy`,
  `fill_copy`, `print`, `encode`, `decode` of arrays, sequences, records and
  oneofs) invoke the operations of their element types, so `ir/Generics.java`
  writes their code as IR for each type they are used with, in a class of its
  own (`g.`). The parts that need no other operation (`Forms`, `Codec`,
  `Istreams`) are runtime methods the interpreter uses too. So are the
  operations that return a `date`: a runtime method gives the six fields, and
  `date$create`, written in CLU, makes the date.
- **No bridge.** In the early stages of the implementation the back end
  called the interpreter's objects for the operations it did not translate
  yet (the "bridge"). That is gone: generated code needs
  nothing of the interpreter, and compiled classes hold nothing that means
  something only in one program, which compiling ahead of time requires.
- **Stopping a program.** With the option `cancellable`, every routine entry
  and every 4096th iteration of a loop check whether the thread was
  interrupted (a count per class in the static field `$poll`). A check in every
  iteration made a loop over `array$elements` five times slower, because the
  JIT compiler then reloads the fields of the array each time. So the option is
  off on the command line (Ctrl+C ends the JVM) and in the bundled library, and
  on in the tests (`-Dclu.jvm.cancellable=true`). `CancellationTest`
  interrupts programs in every kind of loop.

## 11. Debug information and the debugger

**In every class file today:** `SourceFile`, a `LineNumberTable` entry for
every statement (in an instance of a module from another file, the lines refer
to that file), and a `LocalVariableTable` with the CLU names.

**Planned.** The debugger was postponed; the language server came first
(`docs/language-server.md`). The plan:
- A `SourceDebugExtension` text `CLU 1` describes what the standard tables
  cannot: the CLU routine and instance of each method and its kind (routine,
  part, body, iterator copy), where a variable lives if not in a local slot
  (field of a body, holder slot of a part), the signals of each routine and the
  regions of `except` statements, and the CLU types needed to show values.
- A debug mode `-g` with no cutting below 64 KiB, so that a routine's variables
  stay in one frame.
- `org.clu.dap`: a DAP adapter over JDI. Parts and iterator copies merge into
  one CLU frame; stepping from a `yield` goes into the loop body. With the
  status ABI there is no Java exception to stop on, so the debugger breaks on a
  runtime method that records a signal in debug mode and decides from the
  `CLU 1` regions whether it is handled.

## 12. Start and command line

- The launcher creates the `CluLoader` and runs `start_up` on a thread with a
  1 GiB stack (`clu.stackSize` changes it for tests).
- On the startup path the runtime uses no lambdas, no `invokedynamic` string
  concatenation and no reflection, which saved 8–15 ms per program in the
  Algol Z compiler.
- A program of one line takes about 0.35 s: about 85 ms to start the JVM,
  130 ms to check the program against the front of the library, the rest for
  linking, translating and running.
- **AOT cache (open).** The AOT cache of JDK 25 brought hello world from about
  0.33 s to 0.23 s (from a training run of a program of one line). It depends on
  the path of the jar and of the JDK, so it belongs in a start script, not in
  the jar:

  ```
  java -XX:AOTCacheOutput=clu.aot -jar clu-jvm.jar hello.clu    # once
  java -XX:AOTCache=clu.aot -jar clu-jvm.jar program.clu
  ```

  Program classes cannot go into the cache, because they are defined by
  `CluLoader`. A design with `invokedynamic` call sites could define them in
  the application loader; it is kept in reserve in case the start needs it.
- **System properties for debugging:** `clu.jvm.verify=true` runs the
  class-file verifier on every generated class, `clu.jvm.dump=DIR` writes the
  generated classes, `clu.cut=every` puts every statement in a method of its
  own, `clu.jvm.bundled=false` generates the library from its sources, and
  `clu.jvm.decode=true` makes every class from its key.

## 13. Testing and performance

**Correctness:**
- `GoldenTest` runs every golden set on the interpreter and on the back end,
  and on the back end also with every class made from its key, with all units
  compiled, with only the library units compiled and with every statement cut
  (`docs/README.md`, "Tests").
- Every generated class goes through `ClassFile.verify` in the tests.
- `PrimOpsTest`, `AggregateOpsTest`, `LibraryOpsTest`, `GenericOpsTest` and
  `AnyTest` compare both back ends on the operations at the edges of their
  domains, with 32-bit and 64-bit `int`; `IteratorTest`, `OwnAndValueTest`,
  `CounterTest`, `MethodSizeTest` and `UninitializedVariableTest` cover the
  constructs of the sections above.

**Performance** is measured interleaved: round by round every variant once,
one JVM at a time, the median of the rounds. All variants run with the same command
line: on Windows a process scanner slowed down `java` processes whose command
line held certain property names by 0.15 s to 2 s, so switches between
variants go in `JDK_JAVA_OPTIONS`. The benchmark set is every golden
case for which the reference took a second or more when its golden output was
made and that needs no input file. After the performance work, with the start of the JVM
included and the reference compiled with `-opt` (median and range of 5 rounds,
2 for the programs above 10 s):

| Program | Reference | Bytecode back end | Ratio |
|---|---|---|---|
| a program that prints one line | 0.01 s (0.01–0.02) | 0.29 s (0.28–0.30) | |
| `JSON_pointer` | 0.01 s (0.01–0.01) | 0.37 s (0.37–0.40) | 37.30 |
| `Schieber-Vishkin_algorithm` | 0.01 s (0.01–0.02) | 0.38 s (0.38–0.40) | 38.10 |
| `Closest-pair_problem` | 0.11 s (0.10–0.12) | 0.53 s (0.52–0.54) | 4.91 |
| `Latin_Squares_in_reduced_form_Randomizing_using_Jacobson_and_Matthews_technique` | 0.13 s (0.13–0.14) | 0.54 s (0.53–0.60) | 4.04 |
| `Check_Machin-like_formulas` | 0.20 s (0.19–0.20) | 0.54 s (0.53–0.57) | 2.72 |
| `N-smooth_numbers` | 0.32 s (0.29–0.32) | 0.57 s (0.55–0.58) | 1.79 |
| `Extensible_prime_generator` | 0.32 s (0.30–0.37) | 0.61 s (0.60–0.63) | 1.91 |
| `Anaprimes` | 0.33 s (0.32–0.33) | 0.66 s (0.65–0.70) | 2.00 |
| `Legendre_prime_counting_function` | 0.40 s (0.37–0.41) | 0.47 s (0.47–0.49) | 1.19 |
| `Fermat_pseudoprimes` | 0.40 s (0.37–0.41) | 0.43 s (0.42–0.44) | 1.08 |
| `Lychrel_numbers` | 0.46 s (0.44–0.46) | 0.64 s (0.63–0.65) | 1.40 |
| `Multiplicative_order` | 0.51 s (0.46–0.51) | 0.82 s (0.81–0.85) | 1.63 |
| `Factorial_primes` | 0.59 s (0.54–0.60) | 0.72 s (0.70–0.73) | 1.23 |
| `Minimum_multiple_of_m_where_digital_sum_equals_m` | 0.84 s (0.78–0.87) | 0.61 s (0.61–0.61) | 0.73 |
| `Disarium_numbers` | 0.90 s (0.83–0.94) | 0.50 s (0.49–0.51) | 0.55 |
| `Pseudo-random_numbers_Combined_recursive_generator_MRG32k3a` | 0.98 s (0.90–0.99) | 0.72 s (0.71–0.74) | 0.73 |
| `Vampire_number` | 1.00 s (0.94–1.06) | 0.76 s (0.72–0.77) | 0.76 |
| `Pierpont_primes` | 1.04 s (0.97–1.08) | 0.92 s (0.90–1.00) | 0.89 |
| `Pancake_numbers` | 1.12 s (1.03–1.15) | 1.01 s (0.98–1.03) | 0.90 |
| `Amicable_pairs` | 1.17 s (1.08–1.20) | 0.90 s (0.84–0.91) | 0.76 |
| `Earliest_difference_between_prime_gaps` | 1.55 s (1.43–1.57) | 1.90 s (1.63–1.97) | 1.22 |
| `Cut_a_rectangle` | 1.61 s (1.49–1.64) | 0.83 s (0.82–0.84) | 0.52 |
| `Numbers_with_equal_rises_and_falls` | 1.82 s (1.71–1.87) | 1.03 s (1.00–1.03) | 0.56 |
| `Composite_numbers_k_with_no_single_digit_factors_whose_factors_are_all_substrings_of_k` | 1.84 s (1.74–1.88) | 1.43 s (1.37–1.49) | 0.78 |
| `Numbers_k_such_that_the_last_letter_of_k_is_the_same_as_the_first_letter_of_k_1` | 2.09 s (1.97–2.13) | 0.71 s (0.71–0.85) | 0.34 |
| `Universal_Turing_machine` | 2.47 s (2.40–3.31) | 2.15 s (2.04–2.99) | 0.87 |
| `Forbidden_numbers` | 2.76 s (2.74–3.61) | 0.94 s (0.92–1.33) | 0.34 |
| `Four_is_the_number_of_letters_in_the` | 2.79 s (2.77–3.83) | 1.44 s (1.42–2.23) | 0.52 |
| `Paraffins` | 2.96 s (2.88–3.91) | 1.95 s (1.94–2.72) | 0.66 |
| `Aliquot_sequence_classifications` | 8.68 s (8.37–11.3) | 2.71 s (2.52–2.93) | 0.31 |
| `Recaman_s_sequence` | 16.7 s (16.3–17.0) | 7.11 s (6.91–7.32) | 0.43 |
| `Summarize_and_say_sequence` | 20.2 s (19.4–20.9) | 2.64 s (2.55–2.72) | 0.13 |
| `Peaceful_chess_queen_armies` | 26.5 s (25.9–27.1) | 19.5 s (19.2–19.8) | 0.74 |
| `Super-d_numbers` | 27.9 s (27.4–28.4) | 6.38 s (5.41–7.36) | 0.23 |
| `Chowla_numbers` | 36.7 s (36.2–37.2) | 16.5 s (16.2–16.8) | 0.45 |
| `Self-describing_numbers` | 50.0 s (49.3–50.7) | 5.02 s (4.34–5.70) | 0.10 |
| `Radical_of_an_integer` | 56.9 s (53.7–60.1) | 49.9 s (49.4–50.4) | 0.88 |
| `Arbitrary-precision_integers_included` | 69.0 s (68.2–69.7) | 42.6 s (42.2–43.0) | 0.62 |

The geometric mean of the ratio is 0.96 over all 38 programs, and 0.51 over
the 22 for which the reference takes a second or more; the back end is faster
on 24 of the 38. Below a second the start decides.

How the slowest case was found: Java models of the generated code had
missed the cause twice, so the generated class itself ran from a Java harness
next to a Java transcript of it over the same runtime classes, and the
transcript was changed one feature at a time. That found the shape of the
counted loop and the checked counters (section 8).

## 14. History

The back end was built in this order, each step ending with its golden cases
passing:

1. The IR, a lowering of a first subset, the IR verifier, the generator with
   the size measurement, the loader and `--backend=jvm`.
2. Procedures, the basic types, assignments, `if`, `while`, counted `for` and
   `stream` output.
3. Signals with the status ABI, `except`, `exit`, `resignal`, `failure`, and
   the overflow and division checks.
4. Arrays, sequences, records, oneofs and `tagcase`.
5. User iterators with body classes and copies per loop.
6. Clusters, own variables, procedure and iterator values, several results;
   from here on every golden case ran.
7. The whole library without the interpreter: runtime methods, generic
   operations, `any`, dates. This came before compiled units, because classes
   compiled ahead of time must not refer to objects of the interpreter, which
   exist only in one program.
8. Compiled units and the library compiled at build time.
9. Cutting of large methods in measured rounds; the back end became the
   default.
10. Performance: interrupt checks off by default, one comparison for array
    bounds, constants computed when compiling, counted loops, counters
    without checks. The 26 Rosetta tasks once too slow for the interpreter
    became solutions.

The debugger is still open; the language server came first
(`docs/language-server.md`).

## 15. Open questions

- Startup: the custom loader against an `invokedynamic` design that lets the
  AOT cache hold program classes (section 12).
- Whether iterators are worth inlining in shapes other than those measured
  (section 6).

Not planned:

- **Strings built piece by piece.** Repeated `s := s || x` builds a string in
  quadratic time, but a rope or a builder behind `string` would touch every
  string operation of the runtime and the library, and a pattern in the
  compiler that keeps such a string in a builder inside a loop would have to
  show the current value to every handler that reads it. Of the Rosetta
  programs in the corpus, 11 build strings this way, all of them short, and
  none spends measurable time in it. Long strings can be built with an
  `array[char]` and `string$ac2s`.
- **32-bit counters with 64-bit `int`.** A prototype gave counted loops
  (`int$from_to` without a step) a Java `int` counter when `int` has 64 bits
  (A), and in addition used that counter directly as the index of `a[i]` when
  the body does not assign the variable (B). Measured on the 31 golden
  programs with 64-bit `int` that use such loops and run for a second or more
  (interleaved, rotating order, 6 rounds for the shorter and 3 for the longer
  programs), the geometric mean of the time against the unchanged back end
  was 0.99 for A and 0.98 for B; a program that the prototype does not change
  varied by ±6 %. One program gained clearly: `Circular_primes`, whose inner
  loops do multi-precision arithmetic on `array[int]`, went from 27.5 s to
  19.9 s with B (ratio 0.72); `Peaceful_chess_queen_armies` gained 4 %, every
  other program stayed within the noise. A correct implementation would need
  a second copy of each such loop, chosen at run time when the bounds fit in
  32 bits, because in programs like `Circular_primes` the bounds come from
  parameters and cannot be proved small when compiling. For one program in
  the non-default mode that is not worth the larger methods and the risk.

## Appendix A. Prototype measurements

These measurements were made before the implementation, with hand-written
Java in the shape the generator would produce (JDK 25.0.5, Windows 10, 12
logical processors). Another workload ran at the same time, so the variants
ran interleaved, 9 rounds (15 for the groups with a large spread), and the
results are medians of the per-round ratio to the reference of the group. The
decisions rest only on differences much larger than the spread (factors of 1.5
to 25), and the benchmarks of the generated code (section 13) bear them out.

### A.1 Iterators

`pairs(n)` yields every `(i, j)` with `1 <= i < j <= n` (half a million
elements per loop); k different loops use it in turn. Ratios to the inlined
loop, which takes about 1 ns per element; first pass / second pass.

| Variant | 1 loop | 3 loops | 8 loops |
|---|---|---|---|
| iterator inlined (reference) | 1.00 | 1.00 | 1.00 |
| generator, structured as javac would compile it | 1.11 / 1.10 | 1.38 / 1.19 | 1.33 / 1.46 |
| generator, entry switch into the inner loop | 1.90 / 1.70 | 2.21 / 2.02 | 2.07 / 2.07 |
| callback, shared iterator method | 1.07 / 1.09 | 5.01 / 3.77 | 4.14 / 4.05 |
| callback, iterator copied per loop | 1.08 / 1.05 | 1.24 / 1.22 | 1.33 / 1.29 |

A recursive iterator over a perfect binary tree of depth 18, against a
hand-written recursive walk:

| Variant | 1 loop | 8 loops | bytes/element |
|---|---|---|---|
| recursive walk (reference) | 1.00 | 1.00 | 0 |
| generator, one object per level | 23.3 | 19.9 | 64 |
| callback, shared iterator method | 1.22 | 1.86 | 0 |
| callback, iterator copied per loop | 1.12 | 1.19 | 0 |

### A.2 Signals

A procedure signals `not_found` for odd arguments, and the caller handles it;
callee and intermediate routines not inlined. With three frames the two
intermediate routines resignal.

| Variant | ns/call, 1 frame | ratio | ns/call, 3 frames | ratio |
|---|---|---|---|---|
| no signal | 2.08 | 1.00 | 3.84 | 1.00 |
| exception, new | 59.9 | 30.1 | 157.3 | 40.3 |
| exception, preallocated | 56.3 | 26.7 | 145.9 | 37.9 |
| status field | 2.29 | 1.25 | 5.54 | 1.35 |
| exception, callee inlined | 4.23 | 2.10 | — | — |

### A.3 Overflow checks

`s := s + a[i]` over 65,536 small values. Ratios to the unchecked loop (about
0.3 ns per element, vectorized by C2); first pass / second pass.

| Variant | `int` | `long` |
|---|---|---|
| unchecked (reference) | 1.00 | 1.00 |
| `Math.addExact`, one handler around the loop | 1.06 / 1.02 | 1.08 / 1.25 |
| xor test | 1.51 / 1.48 | 1.64 / 1.48 |
| widen to `long`, compare | 2.08 / 2.11 | — |

### A.4 Several results

`q, r := divmod(x, 7)` in a loop.

| Variant | inlined | not inlined | bytes/call, not inlined |
|---|---|---|---|
| second result in a static field | 1.00 | 2.35 | 0 |
| result object | 1.03 | 4.48 | 24 |

When the callee is inlined, escape analysis removes the result object; when it
is not, the object costs twice the time and allocates.
