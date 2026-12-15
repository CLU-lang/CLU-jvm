# Bytecode back end: design

Status: design. Nothing in this document is implemented yet. The decisions on
iterators, signals, overflow checks and multiple results rest on prototype
measurements (appendix A).

The back end compiles checked CLU programs to JVM class files (JDK 25 or
later). It sits next to the tree-walking interpreter, which stays as the
reference and as a fallback. The goals, in order:

1. The same observable behavior as the interpreter and the reference
   implementation, on every golden case, with `int` of 32 and of 64 bits.
2. Fast code after warm-up. Generated code must be shaped so that HotSpot's C2
   compiles and inlines it well.
3. Room for a VS Code debugger (DAP) and the language server, without a second
   code generator.
4. The separate compilation model of `docs/separate-compilation.md`.

## 1. Constraints

**HotSpot.**
- A method with more than 8000 bytes of bytecode is never JIT-compiled
  (`HugeMethodLimit`, `DontCompileHugeMethods`); it runs in the interpreter
  for the life of the program.
- C2 inlines a hot callee up to 325 bytes (`FreqInlineSize`), a cold one up to
  35 bytes (`MaxInlineSize`).
- Type profiles are kept per bytecode of a method, not per caller. A call site
  in a shared helper sees the receivers of all its callers. More than two
  receiver classes make the site megamorphic: a virtual call that is never
  inlined.
- Code that runs once (`start_up`, own-variable initialization) reaches C2 only
  through on-stack replacement of its loops, without a useful profile.
- C2 optimizes loops only if they are reducible. A loop with two entries gets
  almost no loop optimization (appendix A.1: 2x slower).
- An exception that crosses a frame that is not inlined is expensive: the VM
  unwinds the stack and searches the handler tables (A.2: about 55 ns for one
  frame, 150 ns for three).

**CLU.**
- `int` is 32 bits in the reference language; `--int-bits=64` selects 64. The
  width is fixed at compile time and recorded in every class file
  (`docs/separate-compilation.md` §6).
- `real` is IEEE single precision, as in the reference implementation.
- There are no nested routines and no closures. Procedure values denote
  top-level routines or cluster operations, possibly instantiated.
- A program is single-threaded.
- Every routine lists its exceptions. An exception that a caller does not
  handle becomes `failure` in the caller.
- Iterators are invoked only by `for` statements. The body of the `for` may
  leave the loop with `break`, `return`, `exit` or an exception.
- Parameterized modules can be instantiated without bound (polymorphic
  recursion), so instances are created at run time.

**Debugging.** Line numbers, variable names and values, stepping and stops on
exceptions must work on the generated code (section 11).

## 2. Lessons from earlier JVM compilers

Three earlier compilers by the same author target the JVM: a68j (Algol 68),
Mirfak (Algol 27) and m3j (Modula-3). They agree on these points, and this
design adopts them:

- **Measure method sizes; never estimate.** All three generate the class, parse
  it back with the ClassFile API and read `codeLength()`. Methods over the
  limit are cut in rounds. Estimates from tree sizes were off by more than a
  factor of 10.
- **Loops of run-once code become methods of their own**, so C2 compiles them
  with a full profile (a68j: one benchmark from 15 s to 11 s).
- **No megamorphic call sites on hot paths.** a68j replaced a single closure
  class that called a `MethodHandle` with one class per routine: 69 ns to 3 ns
  per call. Mirfak emits checks inline instead of in a shared helper, because
  a shared helper has a single profile.
- **Typed representations.** Mirfak: struct classes per list of field kinds,
  one class per union (a class per alternative was slower). m3j: structurally
  equal types get the same class name in every unit.
- **Overflow checks with `Math.addExact` and its relatives**, which are C2
  intrinsics; the `ArithmeticException` handler leads to a cold path. Mirfak
  replaces the call by one compare when an operand is constant.
- **Arrays in loops:** load storage, offset, lower bound and length into locals
  before the loop, and use an `int` counter in the canonical shape, so that C2
  can remove its own range checks and unroll.
- **Stackless exceptions** (`super(null, null, false, false)`), and few of
  them across frames.
- **A lean runtime:** no lambdas, no JDK `invokedynamic` bootstraps and no
  string concatenation by `invokedynamic` on the startup path (Mirfak: 8–15 ms
  per program). The program runs on a thread with a 1 GiB stack.
- **A debugger over JDI with a DAP adapter** (Mirfak and m3j): line and local
  variable tables, plus a `SourceDebugExtension` text that describes what the
  standard tables cannot (where a variable lives, which methods are parts of
  one routine). A debug mode turns off the transformations that hide variables.
- **One front end for compiler, debugger and language server.** m3j uses a
  separate front end for its language server and pays for it with diagnostics
  that differ from the compiler's. This port shares one front end already.

## 3. Pipeline

```
source ─ Lexer/Parser ─ Sema (Analysis) ─ IR lowering ─ IR passes ─ Gen ─ size check/cut ─ class files
```

- **Front end:** unchanged. `org.clu.sema.Analysis` provides symbols, types,
  denotations and resolved operations (`OpRef`) for every node.
- **IR (`org.clu.ir`):** a typed tree of immutable records under a sealed
  interface, one form per construct the generator needs. Every node carries
  its `Type` and an `Origin` (source file, span, and whether it comes from the
  program, the library or an instantiation). The IR is resolved: names are
  variables or routine references, operations are bound to their cluster.
- **Passes**, each of which can be switched off for comparison:
  - resolve built-in operations to intrinsic forms (`int$add`, `array$fetch`,
    `string$size`, the built-in iterators);
  - fold constants and equates;
  - range facts (loop counters, constant operands) that remove overflow and
    bounds checks;
  - iterator lowering (section 7);
  - a verifier that checks the invariants of each phase.
- **Gen (`org.clu.jvm`):** writes class files with `java.lang.classfile`. A
  custom `ClassHierarchyResolver` knows the classes generated in the same run.
- **Size check and cutting** (section 10).

The IR is also the **intermediate form** that a compiled library carries for
its parameterized modules (`docs/separate-compilation.md` §5). It is
serialized in a versioned binary format inside a class-file attribute. The
specializer at run time reads it, binds the type parameters and runs the same
passes and the same generator.

There is no IR interpreter. The tree-walking interpreter and the reference
implementation are the oracles.

## 4. Value representation

| CLU | JVM | Notes |
|---|---|---|
| `int` | `int` (`I`) with 32 bits, `long` (`J`) with 64 | fixed per compilation |
| `bool` | `boolean` (`Z`) | |
| `char` | `char` (`C`) | values 0–255 as in the reference implementation |
| `real` | `float` (`F`) | single precision; as in the reference implementation, arithmetic does not signal |
| `null` | a constant of `org.clu.rt.Null` | |
| `string` | `java.lang.String` | Latin-1, so the JVM stores one byte per character |
| `array[t]` | final class per element kind: `ArrayI`, `ArrayJ`, `ArrayZ`, `ArrayC`, `ArrayF`, `ArrayO` | typed storage, offset, size, low bound |
| `sequence[t]` | a plain Java array: `int[]`, `long[]`, …, `Object[]` | immutable, low bound always 1 |
| `record`/`struct` | a layout class per sequence of field kinds (`clu.s.R$IJO`) | typed fields, sorted by selector name |
| `oneof`/`variant` | one runtime class `Oneof` with `int tag`, `long prim`, `Object ref` | primitive values packed into `prim` |
| cluster type | its rep, unwrapped | `up`, `down`, `cvt` generate no code |
| `any` | `CluAny`: value (boxed if primitive) plus canonical type descriptor (M7c: the text of `TypeKeys`) | |
| proctype, itertype | an interface per JVM signature (section 5) | |

- Record and struct differ in mutability and equality, not in layout, so they
  share layout classes. The type identity that `force` and `any` need lives in
  the type descriptor, not in the class.
- Layout classes are created on demand by the class loader (section 6), so no
  unit defines its own class for a structural type.
- An array element of a cluster type has the kind of the cluster's rep.

## 5. Routines and calls

- **A routine is a `static` method** with typed parameters and a typed result.
  Non-parameterized modules of a unit are methods of the unit's class; an
  operation of a cluster is a method of the cluster's class.
- **Calls to known routines are `invokestatic`.** Almost every call in CLU is
  to a known routine, because there are no closures and operations are bound
  statically. There is no `invokedynamic` on hot paths.
- **Several results** (`returns (int, string)`): the first is the method's
  result, the others go to static fields of the callee's class, which the
  caller reads right after the call. A program is single-threaded and the
  fields are read before any other call, so recursion is safe. When the call
  is not inlined, this costs half of a result object and allocates nothing
  (A.4).
- **Procedure values:**
  - one interface per JVM signature (`clu.p.P$<descriptor>`, hashed if long),
    with one method `call`;
  - a routine used as a value gets one final class with a singleton instance
    that implements the interface and calls the static method.
  - Each call site through a procedure value keeps its own profile and sees
    only the routines that actually reach it, so it stays mono- or bimorphic
    where the program allows. This is a68j's design; a single class around a
    `MethodHandle` was 20x slower per call.
- **Own variables** are static fields of the class of the routine or of the
  cluster instance. They are initialized by a static `own$init` method, which
  the routine calls on first entry (a guarded static flag), matching the
  interpreter's order: cluster first, then the routine.
- **Uninitialized variables:** the JVM verifier demands definite assignment.
  Every local is set to zero or `null` at its declaration where the generator
  cannot prove an assignment first.

**As implemented (M5).**
- **Own variables** live in a class of their own, the home of the variables
  (`o.` keys, section 6): one home per routine instance that declares own
  variables and one per cluster instance whose cluster does. A home has a
  public static field per variable, the flag `ready` and the method `init`,
  which sets the flag and runs the initializations; the home of a routine
  first calls `init` of its cluster's home. A routine instance of the
  program starts with `if (!ready) init()` on its home, or on its cluster's
  home if only the cluster has own variables. Iterators, the bodies of their
  loops and routine values reach the fields directly, so own variables are
  never copied into a body. A separate class was needed because an iterator
  has no class of its own that every specialization shares, and a cluster
  instance has none at all. An exception in an initialization that is not
  handled there becomes a failure, as in a routine.
- **Several results** of a routine instance stay in its static fields
  `r1`, ... as described above.
- **Routine values.** Every routine used as a value, written in CLU or
  implemented in Java (such as `int$add` or `array[int]$elements`), gets a
  final class with one object in `INSTANCE` (`v.` keys). Its method is
  generated from a small routine that the lowering makes at the place where
  the value is written: it invokes the routine with its own arguments,
  returns its results or yields its values, and resignals every exception of
  the type. The class implements the interface for the kinds of the type
  (`p.` keys): `call(args)` returns the result, or an array of the results if
  there are several (boxed the interpreter's way, which is rare and simple);
  `iter(args, body)` takes any body that extends the base class for the kinds
  of the values and returns the status of section 7. A for statement over an
  iterator value creates its body class as for a known iterator and invokes
  `iter` through the interface. The wrapper of an iterator written in CLU
  forwards its body to the iterator specialized to the base class, so a loop
  over a value costs one more interface call per loop, not per value.
  Because there is one object per routine, `proctype$equal` (identity) needs
  no change.

## 6. Clusters, parameterized modules and the class loader

**Names.**

| Kind | Class |
|---|---|
| routine instance (every routine, with or without parameters) | `clu.i.<escaped key>` |
| layout class for records and structs | `clu.s.R$<kinds>` |
| procedure value interface | `clu.p.P$<descriptor>` |

As implemented so far (M0 to M5), every generated class is in the package
`clu.i`; the first letters of the key tell its kind, and the class name is
the escaped key as described below:

| Key | Class |
|---|---|
| `u.<instance>`, `l.<instance>` | routine instance of the program or of the library |
| `b.<instance>#<n>` | body of the `n`th for statement over an iterator in an instance |
| `c.<iterator>\|<body>` | iterator instance specialized to one body class |
| `y.<kinds>` | abstract base class of bodies that take values of these kinds |
| `o.<instance or cluster instance>` | home of own variables |
| `v.<instance>`, `v.j.<operation>` | routine value of a routine written in CLU or implemented in Java |
| `p.p.<kinds>.<kinds>`, `p.i.<kinds>.<kinds>` | interface of procedure or iterator values |

Records, structs and oneofs keep the interpreter's representation until M7, so
there are no layout classes yet.

- **One class per routine instance**, with one public static method named
  after the routine. A routine without parameters is an instance with no
  arguments. Grouping the routines of a unit into one class was dropped:
  routines are created when first invoked, so a unit class would either be
  generated whole (including the unused library routines) or grow later,
  which a JVM class cannot.
- **The key** names the instance completely: `l.` or `u.` for library or
  program, the cluster with its actual parameters, the routine with its own,
  as in `u.stack[int]$push` or `l.table[string,int]$lookup`. In type arguments
  a cluster of the program carries a `@` before its name, so a program cluster
  that hides a library cluster gives a different key.
- **The class name** is the key with every character other than `a`–`z`,
  `0`–`9` and `_` escaped (`^x` for an upper-case letter, `$hh` for other
  characters), so the mapping is injective and safe on file systems that
  ignore case (`docs/separate-compilation.md` §5, "Names on the JVM"). A name
  longer than 200 characters is replaced by a 128-bit hash of the key; the
  registry detects the extremely unlikely collision and stops with an
  internal error.

**Loader.** All program classes are defined by one `CluLoader`:

- it loads the classes of compiled units from directories and jars;
- when the JVM resolves a name in `clu.i`, `clu.s` or `clu.p` that does not
  exist yet, `findClass` creates it: an instance from the intermediate form of
  its module, a layout class from its kinds, an interface from its
  descriptor;
- a class found precompiled (for example in a jar produced by `cluc`) is used
  instead of creating it. The class name is the canonical key, so a
  precompiled and a generated instance can never both exist.

Consequences:

- **Calls into instances are plain `invokestatic`**, resolved lazily by the
  JVM's own linkage. Polymorphic recursion works, because a name is only
  resolved when its call is first executed.
- **One instance per canonical key per program**, which gives one set of own
  variables and one type identity, as CLU requires
  (`docs/separate-compilation.md` §5).
- Inside an instance the type parameters are constants. Operations required by
  `where` clauses are direct calls to the operations of the actual types, and
  calls to further instances have names known at specialization time.
- The runtime contains the IR passes and the generator (not the front end),
  because it specializes at run time.
- JDK 25's AOT cache stores only classes of the built-in loaders. It can hold
  the runtime and the generator but not program classes. The alternative
  design, `invokedynamic` with a `ConstantCallSite` per call site (as m3j's
  `Link.call`), would allow defining program classes in the application
  loader. It is kept as a fallback if startup measurements call for it.

**Compiled units (M6a).** `clu --compile OUT units...` translates units ahead
of time (`jvm/Units.java`); a program then runs with them as `--lib OUT`, or
is itself one of them (`clu OUT.jar`). What was built:

- **Every class can be made from its key.** `jvm/KeyReader.java` reads a key
  back with the symbols of an analysis: routine instances (`u.`, `l.`),
  homes of own variables (`o.`), generic operations (`g.`), base classes and
  interfaces (`y.`, `p.`), bodies (`b.`, by lowering the function that
  contains the loop and finding the loop by its number) and iterator copies
  (`c.`). A class name is the escaped key, so the key comes back from the
  name (`Names.key`); a set records the keys of the names that are hashes.
  Only routine values (`v.`) need the class that names them: their classes
  are compiled with every unit that makes such a value. The test mode
  `-Dclu.jvm.decode=true` makes every class from its key; all golden cases
  pass in it (`GoldenTest`, `-jvm-keys`).
- **Two realms** (`jvm/Realm.java`). The front realm has the units given as
  source and only the interfaces of the compiled units; it checks the program
  and translates its own units. The full realm analyzes the sources of all
  units, and is made only when a class of a compiled unit is missing. The
  realms meet only in class names: the code of one invokes the classes of the
  other by name, and a name means the same code in both. A class is made by
  the realm that registered it if that realm has its code, otherwise by the
  realm that has it, from its key.
- **Interfaces with representations.** Code compiled against an interface
  passes values of a cluster type in the form of the representation, so the
  stored interface has `rep = <type>` instead of `rep = any`, and its hash
  covers the representations. The front realm takes the kinds of the
  compiled clusters from it. A routine of an interface unit is implemented in
  CLU, by a compiled unit; only the specifications of the library are
  implemented in Java (`ProgramIndex.isJava`).
- **What a set holds.** The classes whose code belongs to the compiled units
  or to the library, and the classes made only of the types and kinds they
  name (generic operations, routine values, interfaces). Instances of the
  modules of other units, and copies of their iterators for the loops of the
  compiled units, are left to those units: they are made from the stored
  source when the program runs. So a change to the body of a unit requires
  compiling only that unit again. The roots are the routines without
  parameters; classes whose names would be hashes, such as the endless
  instances of polymorphic recursion, are made when the program runs.
- **Layout** (`jvm/CompiledSet.java`, `jvm/CompiledUnit.java`): the classes
  under `clu/i/`, and for each unit in `META-INF/clu/UNIT/` its interface,
  its source and include files, and `unit.properties` with the width of
  `int`, the conventions of the generated code (a version number and a hash
  of the text of the library, `Units.abi()`), the hash of the interface and
  the hashes of the interfaces of the units it refers to.
- **Linking** (`Units.link`) rejects units of another width of `int` or
  another version, two units with one name, two programs, a missing unit and
  a unit compiled against another interface of a unit it uses, each with a
  message that names the unit to compile again.

Deviations from the plan above: there is no serialized IR. The intermediate
form of a compiled unit is its source, which the front end analyzes again
when a class must be made from it; the runtime therefore includes the front
end. The facts of a unit are files in `META-INF/clu`, not class-file
attributes, so tools can read them without parsing classes.

**The library compiled at build time (M6b).** The library modules written in
CLU (`bigint`, `date`, `file_name`, `file_spec` and the parts of PCLU's
`misc.lib` and `useful.lib`) are treated like compiled units that every
program uses (`jvm/BundledLibrary.java`):

- **The build** runs `BundledLibrary` after compiling the Java sources
  (`exec-maven-plugin`, phase `process-classes`). It writes below
  `org/clu/lib/bundled/` the interface of each module, with its
  representations, and for 32-bit and 64-bit `int` the classes of the
  modules without parameters and every class they need (210 for each width),
  with an index of the class names. `library.properties`, written last,
  records the hash of the library sources and `Units.abi()`.
- **Two forms of the library** (`sema/Library.java`). `Library.get()` analyzes
  the sources, bodies included; `Library.front()` analyzes `builtin.spc` and
  the bundled interfaces. They have distinct symbols, and a program records
  the form it was analyzed with (`Program.library()`); everything that looks
  up a library symbol asks the program's form. On the JVM the program is
  checked against the front, and the full library becomes part of the full
  realm: it is analyzed only if the program needs a class the build did not
  compile, an instance of a parameterized library module such as
  `quicksort[point]`, or a copy of a library iterator for a loop of the
  program. Of 397 golden cases (32-bit, corpus and solutions, up to 3 s) one
  needs it (`Anagram_generator`). The interpreter runs the sources and uses
  the full library.
- **The class path** ends with the bundled classes of the program's width
  (`ClassPath.withLibrary`), so a class is taken from the compiled units,
  then from the library, and only then generated. Units compiled with
  `--compile` no longer contain classes of the library.
- **Stale classes are not taken.** The bundled library is used only if
  `library.properties` names the hash of the library sources and the ABI of
  the running code; otherwise the front is the full library and every class
  is generated, as before. In a jar file the build made, the hash is taken
  from `library.properties` (hashing the sources took 66 ms of the start);
  in a directory of classes it is computed, since the sources may have
  changed since the build. `-Dclu.jvm.bundled=false` turns the bundled
  classes off; the golden runs with every class made from its key do so, to
  keep generating the library from its sources under test.
- **Checks** (`BundledLibraryTest`): the build is current; the front has the
  exported headings of the full library; more than 400 programs (the reject
  cases, the corpus and the golden sources) get the same diagnostics with
  either form; a program takes the library classes without analyzing the
  library, and one that needs `quicksort[point]` analyzes it once; a compiled
  set holds no class of the library.

## 7. Iterators

**Decision:**
- Built-in iterators (`int$from_to`, `int$from_to_by`, `array$elements`,
  `array$indexes`, `sequence$elements`, `string$chars`, …) become inline
  counted loops (section 9).
- A user iterator becomes a **static method that calls the loop body**, and the
  body is an object of a class generated **for each `for` statement**.
- The iterator method is **cloned per `for` statement**, with the exact body
  class as its parameter type. Every `yield` site then sees one receiver
  class, and C2 can inline the body into the iterator and the iterator into
  the loop.
- A small, non-recursive iterator is **inlined into the `for` statement** as an
  IR transformation: each `yield` becomes the loop body. This is the fastest
  form, but it duplicates the iterator's code, so it is limited by size.

The prototype (A.1) compared five strategies on a flat iterator used by 1, 3
and 8 different loops and on a recursive tree iterator.

| Strategy | Flat, 1 loop | Flat, 8 loops | Recursive tree |
|---|---|---|---|
| iterator inlined into the loop | 1.00 | 1.00 | (not possible) |
| generator object with `next()`, structured | 1.1 | 1.3–1.5 | 20–23x, 64 bytes allocated per element |
| generator, entry switch into the loop (irreducible) | 1.7–1.9 | 2.1 | — |
| callback, one shared iterator method | 1.1 | 4.1 (3.8–5.0 with 3 loops) | 1.9 with 8 loops |
| **callback, iterator cloned per loop** | 1.05–1.08 | 1.3 | 1.1–1.2 |

Ratios are medians over interleaved rounds, relative to the inlined loop
(flat) or a hand-written recursive walk (tree). Where two values are given,
they are the medians of the two measurement passes.

- A generator passes each element of a recursive iterator up through one
  generator object per level and allocates them.
- A shared callback method makes its `yield` call megamorphic as soon as three
  loops use the iterator.
- The cloned callback is close to the inlined loop in both shapes.

**Body class and control flow.**
- The variables of the enclosing routine that the body reads or writes become
  fields of the body object. The routine copies them in before the call and
  back after it. When the iterator is inlined, escape analysis removes the
  object (A.1 shows 0 bytes allocated).
- `yield` calls `body.yield(values)`, which returns an `int` status: continue,
  `break`, `return`, an `exit` to a handler outside the loop, or a pending
  signal. A status other than continue makes the iterator return at once.
- The `for` statement then dispatches on the status. Leaving a loop therefore
  never throws.
- One body class is generated per `for` statement over a user iterator. To keep
  the number of classes down, the bodies of one routine can share a class with
  one `yield` method per loop. That is decided during implementation by
  measuring class-loading cost.

**As implemented (M4).**
- **Classes.** A for statement over an iterator written in CLU gets a body
  class, named after the routine instance that contains the statement and the
  number of the statement in it. The iterator is specialized to the body
  class in a class of its own, whose one static method takes the iterator's
  arguments and the body and returns a status. Both are created by the loader
  when the statement first runs. Body classes extend an abstract class per
  list of yielded kinds, which declares `yield`.
- **Status.** `yield` returns 0 to go on, or: `break`; `return` (the values in
  the fields `rv0`, ...); an exception that left the body (in the field
  `sig`, thrown again at the for statement, so the handlers of the iterator
  never see it); `signal` of the routine (in `sig`); or a status of an outer
  body to pass on (in `ps`). An iterator returns 0 when it ends and every
  other status at once. A signal of the iterator uses the ABI of section 8.
- **Shared variables.** Only the arguments of the routine and the variables
  used both inside and outside the body are fields; the others are locals of
  `yield`. The for statement copies the fields back after the iterator
  returns, also when the iterator throws.
- **Yield from a body.** A body inside an iterator that yields holds the body
  of the iterator's own loop in the field `up` and yields to it through the
  abstract class. A for statement whose body only passes on its values, as in
  `for x: t in walk(left) do yield(x) end`, hands the iterator's own body to
  the inner iterator, so a recursive iterator needs no further classes and
  every `yield` stays monomorphic.
- **No inlining of iterators yet.** Measured on the whole program
  (interleaved, median of 5 runs, quiet machine): 200 million iterations of a
  flat iterator took 6.9 s against 8.8 s for the same loop written with
  `while` (one round: 7.0 s); 52 million elements of a recursive tree iterator
  took 3.75 s against 3.88 s for a hand-written recursive procedure. Inlining
  would save nothing measurable in these shapes; it is left to M9, to be
  decided by the benchmark set.
- **One body class per for statement.** 400 procedures with one loop each
  took 1.12 s with loops over an iterator and 0.85 s with `while` loops
  (median of 7 interleaved runs; 0.56 s for one procedure): about 0.65 ms per
  for statement for its two classes. Sharing a class per routine would save
  less than that, so it is not done.

## 8. Signals and failure

The prototype (A.2) measured a signal that crosses one or three frames that are
not inlined, against the same calls without a signal:

| Variant | 1 frame | 3 frames (with resignal) |
|---|---|---|
| no signal (cost of the calls) | 2.1 ns | 3.8 ns |
| stackless exception, new object | 60 ns | 157 ns |
| stackless exception, preallocated | 56 ns | 146 ns |
| status field checked after each call | 2.3 ns | 5.5 ns |
| exception, callee inlined by C2 | 4.2 ns | — |

An exception is cheap only when C2 inlines the callee and turns the throw into
a jump. Preallocating the exception saves only 6 %. A status check is 25 times
cheaper than an exception across a frame. CLU programs use signals for
ordinary control flow (`not_found`, `bounds`, `bad_format`), so this matters.

**Decision: a status ABI for signals.**
- A routine with an empty signal list has nothing to check at its call sites.
  Most routines are of this kind.
- `signal name(values)` stores the signal's number in the static field
  `Sig.pending` and the values in static fields, then returns a default value.
  Signal names are numbered per program run through an interned table.
- After a call to a routine that can signal, the caller tests `Sig.pending`
  (`getstatic`, `ifne`). The handler code dispatches on the number with a
  switch over the names the `except` statement handles. A name it does not
  handle becomes `failure("unhandled exception: name")` in the caller, as CLU
  requires. `resignal` keeps `pending` set and returns.
- The signals of a routine are known from its interface, also for procedure
  values (their type lists the signals) and across separately compiled units.
- `exit` is a jump inside the method, or a status code out of a part
  (section 10) or a loop body (section 7).
- **`failure` is a real Java exception** (`CluFailure`, stackless). It is rare,
  usually ends the program, and must pass through every frame.
  `except when failure` and `others` handlers catch it through the exception
  table.
- Library operations in Java (`org.clu.rt`) that can signal follow the same
  status ABI. Checks of inlined operations (bounds, `zero_divide`) branch
  directly to the handler or to the failure path.

**As implemented (M2).** The ABI differs from the plan above in its details:
- The pending exception is an object: the static field `pending` of the class
  `clu.Sig`, which the loader of each program generates, holds the
  `CluSignal` (stackless) with the name and the values, boxed the way the
  interpreter boxes them; `null` means none. There are no signal numbers and
  no typed value fields. The allocation happens only on the path of a signal,
  and the same object serves exceptions of the runtime and `failure`.
- Inside a method an exception travels as a thrown `CluSignal` to the handler
  of the innermost `except` or `resignal` statement around it, through the
  exception table, so the operand stack at the place where it arises does not
  matter. After invoking a routine that can signal, the caller tests `pending`
  (`getstatic`, `ifnonnull`); if it is set, it clears it and throws it. `exit`
  throws. The handler compares the name with the names of its arms. Throw and
  handler are in the same method, so C2 compiles the throw as a jump.
- `signal` sets `pending` and returns a zero value; it is never seen by the
  handlers of its own routine. `signal failure(...)` throws from a place
  outside all handlers of the routine. `resignal` catches, compares the name,
  sets `pending` and returns.
- What no handler of a routine handles reaches the handler around the whole
  body, which turns it into `failure(name)`; a failure passes on as it is.
- Operations of the runtime throw their exceptions as `CluSignal` instead of
  setting `pending`: the runtime is shared by all programs and has no state.
  Small ones are inlined by C2, which makes their throw a jump as well.
- Measured (interleaved, median of 5 runs of a whole program with 40 million
  invocations, half of them signalling to a handler in the caller): 1035 ms
  against 818 ms when the routine returns instead of signalling, about 11 ns
  per handled signal, JVM start included in both.

**Overflow** (A.3):

| Check on `s := s + a[i]` | `int` | `long` |
|---|---|---|
| none (reference) | 1.00 | 1.00 |
| `Math.addExact` + handler | 1.02–1.06 | 1.08–1.25 |
| xor test `((a ^ r) & (b ^ r)) < 0` | 1.48–1.51 | 1.48–1.64 |
| widen to `long` and compare (the interpreter's method) | 2.1 | — |

- Addition, subtraction and multiplication use the `*Exact` intrinsics of the
  width in use (`int` or `long`). One `ArithmeticException` handler per
  routine or protected region leads to the `overflow` handler or to failure:
  each `except` and `resignal` statement has one that replaces the exception
  by the CLU exception `overflow`.
- A constant operand turns the check into one compare (Mirfak's `Edge`), and
  loop-counter range facts remove it.
- `div` and `mod` test the divisor for 0 (`zero_divide`) and the pair
  `MIN / -1` (`overflow`) explicitly.
- `real` arithmetic does not signal, as in the reference implementation and the
  interpreter (`Builtins.registerReal`), so it needs no checks. Conversions
  keep the checks the interpreter has.

## 9. Loops, arrays and checks

- **Counted loops.** `for i: int in int$from_to(a, b)` becomes an `int` counter
  in the shape C2 recognizes. The loop leaves before the increment when
  `i = b`, so the counter cannot overflow even when `b` is the largest `int`
  (the form a68j and Mirfak use). The back edge goes to the test `i <= b` at
  the top, which then always holds: the shape of a Java `for` loop with a
  `break` at the end of its body. With the back edge after that test, C2 did
  not take the loop as counted (M9b). With 64-bit `int` the counter is `long`
  unless both bounds are known to fit in `int`. Mirfak then emits an `int`
  version and a `long` fallback, which pays off for loops without an inner
  loop.
- **Array access.** `a[i]` checks `i - low` against the size with one unsigned
  compare and reads `store[off + i - low]`. Inside a loop that does not change
  the array's size (no `addh`, `addl`, `remh`, `reml`, `trim`, `set_low`, and
  no call that may receive the array), the store, offset, low bound and size
  are loaded once before the loop (hoisting, a68j: −38 %). Indices are `int`.
- **Element loops.** `array$elements` and `array$indexes` keep the
  interpreter's semantics (`Nodes.ForArray`): low bound and size are fixed when
  the loop starts, and `elements` checks each fetch against the current bounds,
  ending in `failure` if the body shrank the array. When the body cannot change
  the array, the check is hoisted out of the loop.
- **Strings.** `string$fetch` is `charAt` with a bounds check; `string$chars`
  is a counted loop over the length.
- **Checks are inline**, not in shared helpers, so each site has its own
  profile.

**As implemented (M3).** Arrays, sequences, records, structs, oneofs and
variants are the objects of the interpreter (`CluArray`, `CluSeq`,
`CluRecord`, `CluOneof`), shared by both back ends, because operations of the
bridge still receive them:
- An array or sequence stores its elements as `long` when the element type is
  `int`, `bool`, `char` or `real` itself, and as objects otherwise; a cluster
  represented by `int` is stored boxed, as in the interpreter. Records and
  oneofs store boxed values.
- The lowering turns the common operations into `Ir.Agg` nodes: `fetch`,
  `store`, `size`, `low`, `high`, `empty`, `addh`, `addl`, `remh`, `reml`,
  `top`, `bottom`, `new` and `create` of arrays; `fetch`, `size` and `new` of
  sequences; `get_` and `set_` of records and structs; `make_`, `is_`,
  `value_` and `change_` of oneofs and variants. Constructors become
  `Ir.NewArray`, `Ir.NewSeq` and `Ir.NewRecord`, the loops over `elements`
  and `indexes` `Ir.ForElements`, and `tagcase` a `tableswitch` on the tag.
  The other operations (`fill`, `trim`, `similar`, `copy`, `replace_` and so
  on) stay on the bridge.
- The generator invokes the typed methods of these classes (`fetchL`,
  `storeO`, ...) and the static checks of `org.clu.rt.ArrayOps`, which the
  interpreter uses too: one implementation of the bounds rules.
- The bounds check is the unsigned compare inside `CluArray`, which the JIT
  compiler inlines; the store, offset and bounds are private fields of the
  array, so hoisting them out of a loop is left to the JIT compiler until the
  typed array classes exist. Hoisting, the typed classes `ArrayI` to
  `ArrayO`, plain Java arrays for sequences and the layout classes for records
  are possible since the bridge is gone (M7c) and are measured in M9.

## 10. Method size

**Rule.** No generated method has more than 8000 bytes of code; the class
loader checks every class. The generator measures; it does not estimate.
`org.clu.jvm.Cuts` does the planning, `Gen` the parts (M8).

- **Round 1:** generate the class. Parse it back with the ClassFile API and
  read each method's `codeLength()`. If all methods fit, round 1 is the
  result, byte for byte.
- **Later rounds** (at most 12):
  - Generate the class again with a mark around every statement and around
    every invocation of a part: a local-variable entry named `$cut<n>` whose
    range is the code of the statement. (The design first used
    `CharacterRange` entries; they cannot have an empty range, which the
    code of some statements is.) `CodeAttribute.labelToBci` gives the size
    of every statement and of every run of neighbouring statements of a
    block.
  - For every method above 8000 bytes, plan cuts until it is down to the
    budget of 7000 bytes. The candidates are runs of statements of a block,
    invocations of earlier parts among them, and single statements that are
    not in a block (an arm that is one statement), each of at most 7000
    bytes and more than a guessed overhead of 100 bytes. The plan prefers a
    candidate in fewer loops, then the smallest that removes the rest of the
    excess, else the one that removes most; candidates whose code overlaps a
    chosen one are out. A run is not moved into a part of its own again.
  - Generate again without marks and check. A method that is too large and
    has nothing to cut (one statement of more than 7000 bytes with no
    statements inside, such as a display of thousands of computed elements)
    is reported as unsupported, and the program runs with
    `--backend=interp`.
- **Above 64 KiB** the ClassFile API cannot build the method, so nothing can
  be measured. The class is then generated once with a guess: about 4 bytes
  for every IR node; a block whose statements seem to have more than 16000
  bytes is cut into runs that seem to have at most 6000. The rounds above
  correct the guess by measuring.
- **A part** is a private static method `part$i` (`part$i$j` for a part of a
  part) of the same class, with the type `([J[Ljava/lang/Object;)I`:
  - Its variables travel in two holders, an array of longs for the variables
    of primitive kinds (`float` as raw bits) and an array of objects. A
    variable goes into the holders if the method that invokes the part has
    it before the part runs (a parameter, a variable of a body class, a
    variable the invoking part takes) or uses it outside the run; the other
    variables of the run are the part's own. Holders instead of parameters
    keep the type of every part the same and put no limit on the number of
    variables.
  - Element 0 of a holder is for the value the method returns; element 1 of
    the holder of objects is the body object of an iterator clone, or the
    object `this` of a body class, whose fields the part uses directly.
  - Every way out of the part, an exception included, puts the variables the
    part assigns back into the holders; the invoking method copies them back,
    also when an exception leaves the part, before its handlers see it.
  - It returns a status: completed; return (the method ends with the value
    in element 0, if it has one); `signal failure` (the pending exception
    goes past every handler of the routine); the end of the method `yield`
    of a body class, with its status in element 0; `break`; `continue`.
    Because signals use the status ABI, parts need no exception handlers for
    control flow; an exception thrown by `exit` or by an invoked routine
    passes through the part to the handlers of the invoking method.
  - The invoking method tests only the statuses the run can produce.
- **Declarations.** A declaration without a value is an IR statement of its
  own (`Ir.Declare`), without code. It places the variables, so that a
  variable declared before a loop and used only in its body is a variable of
  the routine, shared with a body class and passed to a part; it keeps its
  value from one iteration to the next. Before M8 the declaration was lost,
  and the body class of a for statement started such a variable afresh in
  every iteration.
- **Large constants** (sequence and array displays with 128 elements or more,
  all constants) are encoded in string constants, numbers in decimal and
  strings with their length, and `org.clu.rt.Displays` decodes them, each
  time the display is evaluated, into the array of elements.
- **Not done: run-once code.** The plan moved loops in `start_up`, in the
  initialization of own variables and in other code that runs once into
  methods of their own, so that C2 compiles them with a profile instead of
  OSR. A loop in a method that runs once still runs through OSR, so the gain
  is doubtful; M9 measures it before anything changes.
- **Testing:**
  - The class loader checks every method of every generated class, so every
    test checks the rule.
  - `MethodSizeTest` generates programs far beyond the limit: long straight
    code, loops with every way out, iterators, loop bodies and bodies that
    yield, `resignal` and failures, own variables, arms in loops, large
    displays; each runs on the interpreter, on the bytecode back end and
    with every statement cut, with 32-bit and 64-bit `int`, and the outputs
    must be the same. A statement that cannot be cut must be reported.
  - With `-Dclu.cut=every` (`JvmProgram.Options.withCutEvery`) every
    statement goes to a method of its own; `GoldenTest` runs the golden
    corpus, the 64-bit solutions and the programs of several units so
    (`-jvm-cut`), the library generated from its sources.

## 11. Debug information and the debugger

**In every class file:**
- `SourceFile`;
- a `LineNumberTable` entry whenever an IR node starts on a new line. In an
  instance of a module from another file, the lines refer to the module's
  source.
- a `LocalVariableTable` with CLU names and exact scopes. Entries for dead code
  are dropped, because HotSpot rejects them.

**A `SourceDebugExtension` text `CLU 1`** (not SMAP; read with JDI's
`ReferenceType.sourceDebugExtension()`) describes what the standard tables
cannot:
- for each method: the CLU routine, the instance (canonical type arguments),
  and its kind (routine, part of a routine, loop body class, iterator clone);
- for each variable whose home is not a local slot: the field of a body object,
  or the holder slot of a part;
- the signals of each routine, and the protected regions of `except`
  statements with the names they handle;
- the CLU type of each variable and the layout of records, oneofs and clusters
  (rep), so that values can be shown in CLU terms.

The text is limited to 64 KiB per class. Classes are small enough for that;
a unit class that exceeds it is split.

**Debug mode (`-g`):**
- no inlining of iterators or of user routines in the IR, so every routine
  keeps its frame and variables;
- no cutting below 64 KiB, so a routine's variables stay in one frame. A
  method over 8000 bytes then runs interpreted while debugging.
- In normal mode the class files must be byte-identical to debug mode with
  the debug attributes stripped wherever the IR transformations agree. A test
  checks this.

**Debugger architecture** (separate plan, after the back end):
- `org.clu.dap`: a DAP adapter (JSON framing, requests) over JDI. `launch`
  compiles with `-g` and starts a child JVM with
  `-agentlib:jdwp=...,suspend=y`.
- **Stepping:** `STEP_LINE` with exclusion filters for `org.clu.*` and
  generated helper classes. Inlined library code carries the line of its call.
- **Frames:** parts and iterator clones merge into one logical CLU frame.
- **`yield`:** stepping from a `yield` goes into the loop body, which matches
  CLU's semantics of an iterator.
- **Signal stops:** with the status ABI there is no Java exception to catch,
  so the debugger sets a breakpoint on the runtime method that records a
  signal (`Sig.raise`, called only in debug mode). Whether the signal is
  handled is decided from the protected regions in the `CLU 1` text, as m3j
  does. `failure` is a Java exception and is caught with an `ExceptionRequest`.
- **Values:** the debugger formats values from the type descriptions in the
  `CLU 1` text. Calling a runtime method inside the debuggee (Mirfak's
  `Inspect`) is the fallback for complex values; it works only in the thread
  that the event stopped.
- **The language server** shares the front end and the `Origin`s with the
  debugger, so a breakpoint set in the editor maps to the same spans the
  compiler used.

## 12. Runtime, startup and command line

**Runtime (`org.clu.rt`):**
- It gains typed static operations for generated code, for example
  `Ints.parse32(String)`, `ArrayI.addh(ArrayI, int)`, `Strings.concat`.
- The interpreter's `Builtins` call the same operations through its boxed
  adapters, so both back ends share one implementation of each library
  semantic.
- The parts of the library written in CLU (such as `pstream.clu`) are compiled
  by the back end itself at build time, in a Maven step, and ship as classes
  (M6b, section 6).

**State of a program.** The runtime classes are shared by every program in a
JVM and hold no mutable static state. Everything that belongs to one program
lives in its generated classes (result fields, own variables, the signal
state of section 8) or in objects reached through its `CluLoader`. This is
what lets `GoldenTest` run several programs in one JVM at the same time, and
it keeps the runtime eligible for the AOT cache.

**No interpreter (since M7c).** Until M7c the back end invoked the
interpreter's objects for the operations it did not translate itself (the
"bridge"): with boxed arguments, through objects that each class fetched from
its loader, and with the interpreter's objects for routines written in CLU
made by the back end (`CompiledRoutine`) so that every routine instance
existed once. All of that is gone: every operation of the library is inline
code, a static method of the runtime, a routine written in CLU or code that
the back end writes for one type (`ir/Generics.java`). A library operation
the lowering does not know is an error of the back end, not a fallback. The
end of a program (`_stop`, an unhandled exception) is handled by
`org.clu.rt.Execution`, which the interpreter uses too.
Consequences:
- Records, arrays and the other objects still have the interpreter's
  representation (`CluArray`, `CluRecord`, ...), shared with the runtime
  methods that both back ends call; the typed classes of section 4 can now
  replace them, as measurements in M9 decide.
- Compiled classes hold no numbers of objects that only mean something in one
  program, so they can be written ahead of time (M6).

**Operations of the basic types.** Since M1 the lowering turns the operations
of `int`, `bool`, `char`, `real` and `string`, the output operations
`stream$puts`, `putl` and `putc`, and `e_form`, `f_form` and `g_form` into
`Ir.Prim` nodes. The generator translates them inline (`Math.addExact` and the
other exact methods for `int`, `fadd` and so on for `real`, comparisons as
jumps that a condition uses directly) or into invocations of typed static
methods of the runtime (`Ints.div32`, `Reals.power`, `Strings.fetch`, ...).
The interpreter invokes the same methods, so each operation has one
implementation. `copy` of these types is the value itself; `bool$not` is
`Ir.Not`; `for c: char in string$chars(s)` is a counted loop (`Ir.ForChars`).

Operations that signal throw a `CluSignal`, and the exact arithmetic throws
`ArithmeticException`; both reach the handlers of section 8. `PrimOpsTest`
compares both back ends on every one of these operations with values at the
edges of its domain, on 32 and 64 bits, also with the exceptions handled
inside the program.

**Operations of the library (M7a).** The other operations of the library that
need no operation of a type parameter are static methods of the runtime, which
the interpreter calls as well: `ArrayOps` and `SeqOps` (the operations of
arrays and sequences beyond element access), `Strings` (`s2ac`, `ac2s`,
`s2sc`, `sc2s`), `Streams` (every operation of `stream`), `Bits` (the bit
operations and `hash`), `Reals` (`sqrt`, `exp`, `log`, `sin`, `cos`, `tan`)
and `Sys` (files and directories, the command line, the environment, the
garbage collector interface, `random`).
- The lowering turns an invocation of such an operation into an
  `Ir.CallStatic` (`ir/RuntimeCalls.java` has the table). The generator finds
  the method by its name and number of arguments, converts each argument to
  the type of its parameter (an int widens to `long`, an object is cast to the
  class of the parameter, an element of an array or sequence is boxed the
  interpreter's way) and the result back to its kind. A method that signals
  throws a `CluSignal`, which reaches the handlers as the exceptions of the
  basic operations do; one with several results returns a `long[]`.
- The state of the library that belongs to one program (the standard streams,
  the files it has opened, the command line, the working directory, the
  generator of `random`) is in an `org.clu.rt.World`. A parameter of type
  `World` is not an argument: the generated code passes the field `world` of
  the class `clu.Env` of the program, which the loader generates and the back
  end sets before `start_up` runs. The interpreter passes its own.
- An operation that takes or returns a `file_name` invokes `file_name$unparse`
  or `file_name$parse`, which are written in CLU, around the method.
- The iterators `stream$scripts`, `stream$_open_streams` and `_environs` are
  loops over the elements of a sequence that a method of the runtime returns.
- `PrimOpsTest`, `AggregateOpsTest` and `LibraryOpsTest` compare both back
  ends on these operations at the edges of their domains, `SystemRoutinesTest`
  checks the system routines on both.

**Generic operations (M7b).** `equal`, `similar`, `similar1`, `copy`,
`fill_copy`, `print`, `encode` and `decode` of arrays, sequences, records,
structs, oneofs and variants invoke these operations of the types of their
elements or fields, and `print` of the basic types and of `stream` invokes
the operations of `pstream`, a cluster written in CLU. The back end writes
the code of such an operation for each type it is used with:
- The lowering turns an invocation into an `Ir.CallGeneric` of an
  `Ir.Generic` (the type with all parameters bound and the name of the
  operation). `ir/Generics.java` writes its code as an IR function, with
  loops over the elements, a `tagcase` over the tags, and invocations of the
  operations of the element and field types that the lowering translates as
  any other invocation: inline for the basic types, a routine instance for a
  cluster, another generic operation for an array of arrays.
- Each such function is a class of its own (key `g.`, method `op`), made when
  first invoked, so a program has one for each type and operation it uses.
  It signals as a routine written in CLU does; `encode`, `decode` and
  `fill_copy` resignal the exceptions of the operations they invoke.
- The text that `print` hands to `pstream` (`Forms`) and the parts of
  `encode` and `decode` that need no other operation (`Codec`: the operations
  of the basic types, the headers of arrays, sequences, records and oneofs)
  are methods of the runtime that the interpreter uses too; so are the
  operations of `istream` (`Istreams`) and the operations of selector types
  that need no operation of a field (`copy1`, `s2r`, `r2s`, `o2v`, `v2o`,
  `r_gets_r`, `r_gets_s`, `v_gets_v`, `replace_`; `equal` of records and
  variants, which is identity). The loops of the interpreter's own objects
  for these operations stay in the interpreter; `GenericOpsTest` compares
  both back ends on every operation, with a cluster that has operations of
  its own as element type, with output cut off by `pstream` and with the
  exceptions of `encode` and `decode`.
- `copy` of an array whose elements are their own copies (int, bool, char,
  real, string, null) is `copy1`; `copy` of such a sequence is the sequence
  itself, which no operation can tell from a copy.

**`any`, `force` and dates (M7c).**
- An object of type `any` is a `CluAny`: the value, boxed the interpreter's
  way, and the canonical text of its type (`ir/TypeKeys.java`, the text the
  keys of generated classes use). Two types are the same exactly when their
  texts are equal, so the descriptor also works across units compiled
  separately (M6). The interpreter's `CluAny` holds the `Type` instead; the
  two back ends never share such an object.
- The lowering converts a value to `any` (`Anys.make`) wherever it goes to a
  place of type `any`: assignments, arguments, results, values of exceptions
  and yields, elements and fields, multiple assignments and the variables of
  `for` statements (through a variable of the value's own type, converted at
  the start of the body). Inside a parameterized module the type is the
  bound actual parameter, since every instance has code of its own.
- `force[t]` is `Anys.force`, which compares the texts and signals
  `wrong_type`; `force[any]` is the identity. As a procedure object `force[t]`
  is a routine value like any other operation of the library.
- The variables of `when` arms and tag arms must have exactly the type of the
  value, as in PCLU, so no conversion is needed there.
- The operations that return a `date` (`now`, `_local_time`, `file_date`,
  `get_date` of streams and istreams) are written by `ir/Generics.java`: a
  method of the runtime gives the six fields, `date$create`, written in CLU,
  makes the date.
- `AnyTest` compares both back ends, also on the conversions that PCLU does
  not translate (multiple assignment and `for` variables of type `any`,
  conversions of type parameters; see `testdata/pclu-notes.md`); the
  conformance test `any_force` checks the rest against PCLU.

**Before the program starts**, the routine instances that can be reached
from `start_up` are translated to the IR and checked, so a construct the
back end does not translate yet is reported before the program writes
anything. Instances made by polymorphic recursion are translated when first
invoked.

**Stopping a program.** With the option `cancellable`, every routine entry
checks whether the thread has been interrupted, and so do the loops, once
in 4096 iterations: each class counts the iterations of its loops in a
static field `$poll`. A count shared by the loops of a class also reaches a
check in nested loops of few iterations each; one in a static field of the
class, not of the runtime, keeps programs that run in parallel apart.
This lets the tests stop a program that does not end. It costs: a check in
every iteration (a volatile read) made a loop over `array$elements` five
times slower, because the JIT compiler then reloads the fields of the array
in every iteration and keeps every bounds check; the counted check still
costs a factor of three there, since the call of the check stays in the
loop. So the option is off by default: the command line runs programs
without checks (Ctrl+C ends the whole JVM), the library compiled at build
time has none (its loops end by themselves, and the loops of a program that
it calls back have their own), and the tests turn the checks on
(`ProgramRunner`; `-Dclu.jvm.cancellable=true` on the command line).
`CancellationTest` interrupts programs in every kind of loop.

**Startup:**
- The launcher creates the `CluLoader` and runs `start_up` on a thread with
  a 1 GiB stack.
- Measured at M0 (hello world, 11 interleaved rounds, one JVM at a time):
  615 ms with the back end against 584 ms with the interpreter, median ratio
  1.03. Most of the time goes to the front end and the library, which both
  back ends share.
- On the startup path the runtime uses no lambdas, no `String` concatenation by
  `invokedynamic` and no reflection.
- Measured at M6b, in one fresh JVM for hello world: checking the program
  against the front of the library takes 130 ms (parsing and checking
  `builtin.spc` and the bundled interfaces, most of it the cold front end),
  linking 45 ms, translating and running 50 ms; starting the JVM itself takes
  85 ms.
  Against M6a (whole runs of `clu --backend=jvm`, 9 interleaved rounds,
  medians): hello world 478 → 357 ms, `100_doors` 478 → 374 ms,
  `Factorial_primes` 1690 → 1588 ms, `Pierpont_primes` 2222 → 2038 ms,
  `Paraffins` 5451 → 5055 ms. The machine was busy with other work, so the
  absolute times are high; the differences of 100–400 ms are the gain.
- An AOT cache for the runtime and the generator is a later step. A first
  try with the AOT cache of JDK 25 (`-XX:AOTCacheOutput` on one training run,
  then `-XX:AOTCache`) brought hello world from about 330 ms to 140 ms; the
  cache depends on the path of the jar and the JDK, so it belongs in a
  launcher script.

**Command line:**
- `clu [--backend=jvm|interp] prog.clu`: `jvm` is the default since M8, when
  the back end passed all golden cases. The system properties
  `clu.jvm.verify=true` (run the class-file verifier on every generated class),
  `clu.jvm.dump=DIR` (write the generated classes) and `clu.cut=every` (every
  statement in a method of its own) help with debugging.
- `cluc [--int-bits=N] [--lib PATH]... [-g] -d DIR FILE.clu...` compiles units to
  class files with their interface and intermediate-form attributes. With
  `--jar` it writes a runnable jar whose `Main-Class` is the launcher.

## 13. Testing and performance

**Correctness:**
- `GoldenTest` runs every golden set with both back ends. The bytecode back
  end gets its own pass lists, which grow milestone by milestone.
- Every generated class goes through `ClassFile.verify` in the tests.
- Stress modes must give the same output as the normal mode: `-Dclu.cut=every`,
  no inlining, and `-g`.
- `MethodSizeTest` checks every generated method.
- The debug-attribute stripping test (section 11).

**Performance:**
- A benchmark set from the corpus and the solutions, plus the Rosetta tasks
  that were excluded as too slow for the interpreter (27 in the end; 26 of
  them are now solutions, M9c).
- Each benchmark is compared with PCLU (native), the interpreter and, for a
  few, hand-written Java.
- Measurements run interleaved: round by round every variant once, one JVM at a
  time, with a changing starting variant. The result is the median and the
  per-round ratio to a reference (appendix A describes the harness).
- `-XX:+PrintCompilation`, `-XX:+PrintInlining` and JFR show whether hot
  methods reach C2 and what is inlined.

## 14. Implementation steps

Each milestone ends with its golden cases green on the bytecode back end and
nothing red on the interpreter. `GoldenTest` runs every golden set on both
back ends; the bytecode back end has pass lists of its own
(`golden-jvm-pass.txt` and so on) and reports what keeps the other cases
from running.

**Order.** M7 comes before M6: classes compiled ahead of time (M6) must not
hold numbers of operations of the bridge, which only mean something in one
program, so the bridge goes first. M7 is done in three parts: M7a, the
operations of the library that need no operation of a type parameter, as
methods of the runtime; M7b, the operations that do (`equal`, `similar`,
`copy`, `print`, `encode`, `decode` of arrays, sequences, records, structs,
oneofs and variants) and `istream`; M7c, `any` and `force`, the operations
that return a `date`, and the removal of the bridge. Compiling the parts of
the library written in CLU at build time moves to M6, which writes compiled
classes in any case. M6 is done in two parts as well: M6a, compiled units;
M6b, the library compiled at build time with the same means.

**Status:** M8 done (see section 10): methods too large for the JVM are
cut in measured rounds, large displays of constants are decoded from string
constants, and `--backend=jvm` is the default of the command line. Every
golden case and every conformance test runs on the bytecode back end; the
golden sets also run with every statement cut. M9a done (see the end of
this section): checks for an interrupt off by default, one comparison for
the bounds of an array index, `int` constants computed when compiling,
division by constants without a call. M9b done: counted loops in the shape
C2 recognizes, increments of counters without the overflow check where they
cannot overflow, runtime methods on the hot path small enough to inline. M9c
done: the 27 Rosetta tasks once rejected as too slow for the interpreter were
judged again; 26 are now solutions with golden cases (`tasks/README.md` and
`tasks/compute.tsv` of the oracle harness), Parallel brute force stays
rejected. The prototypes of appendix A were not measured again: the
decisions they supported are borne out by the benchmarks of the generated
code above. M6 done. M6b (see section 6, "The library compiled at build
time"): the build compiles the library modules written in CLU; a program on
the JVM is checked against their interfaces and takes their classes. M6a
(see section 6, "Compiled units"): units are compiled
ahead of time with `--compile`, and a program runs with them, checked
against their interfaces only; every golden case passes with every class
made from its key, and with all units compiled. M7c done (see section 12, "`any`, `force` and dates"): the
generated code needs nothing of the interpreter; the bridge, the constants of
generated classes and `CompiledRoutine` are gone. M7b done (see section 12,
"Generic operations"). M7a done (see
section 12, "Operations of the library"). M5 done. Since M5 the
back end runs every golden case: 221 corpus cases (223 with 64-bit `int`),
200 solutions (200) and 14 programs of several units, the slow cases
included, with output equal to the golden output. `SpecTest` runs the
conformance tests on both back ends; since M8 none is skipped (`bigint_arith`
and `int_bits` had methods longer than 8000 bytes). `PrimOpsTest` and `AggregateOpsTest` compare
the two back ends on the operations the generator translates itself, at the
edges of their domains; `IteratorTest` on iterators written in CLU and every
way out of a loop body; `OwnAndValueTest` on own variables (of routines and
of clusters, with and without parameters, their order of initialization,
own variables changed by operations the library invokes) and on procedure
and iterator values with several results and exceptions.

A first measurement, interleaved, median of three runs of the whole program
(`Amicable_pairs`, which runs entirely in generated code since M1):
interpreter 10.3 s, bytecode back end 1.5 s (1.46 to 2.80 s); the reference
implementation needed 2.53 s for it when the golden case was made.

After M4, against the reference implementation (oracle32, compiled with
`-opt`), interleaved: per round one run of the native program, timed inside
Linux, and one run of `java -jar clu-jvm.jar --backend=jvm`, timed around the
process, so the bytecode back end includes the start of the JVM, the front
end and the code generation. Median and range of 5 rounds (3 for the last
three programs), on a machine without other load; every output equal to
the golden output. None of these programs uses an iterator written in CLU,
so the numbers measure the state of M3 as well.

| Program | Reference | Bytecode back end |
|---|---|---|
| a program that prints one line | 0.01 s | 0.56 s (0.52–0.66) |
| `Amicable_pairs` | 1.22 s (1.20–1.24) | 1.59 s (1.54–1.69) |
| `Cut_a_rectangle` | 1.68 s (1.63–1.82) | 1.36 s (1.32–1.47) |
| `Pancake_numbers` | 1.25 s (1.16–1.39) | 2.00 s (1.86–2.13) |
| `Pierpont_primes` | 1.07 s (1.06–1.13) | 2.40 s (2.32–2.46) |
| `Factorial_primes` | 0.60 s (0.58–0.71) | 1.88 s (1.70–1.91) |
| `Legendre_prime_counting_function` | 0.47 s (0.44–0.50) | 0.86 s (0.83–1.08) |
| `Paraffins` | 3.09 s (2.98–4.01) | 6.09 s (5.80–6.71) |
| `Recaman_s_sequence` | 17.4 s (17.3–19.1) | 119.0 s (118.7–128.3) |
| `Peaceful_chess_queen_armies` | 27.7 s (27.4–28.0) | 59.9 s (59.8–60.0) |
| `Chowla_numbers` | 37.2 s (37.0–37.3) | 34.4 s (34.3–35.1) |

Starting costs about 0.55 s. `Pierpont_primes`, `Factorial_primes` and
`Paraffins` compute with `bigint`, whose operations still invoke `predict`,
`fill` and `trim` through the bridge. `Recaman_s_sequence` spends its time in
a loop over `array$elements` that compares each element with a value: each
iteration checks for an interrupt (a volatile read, after which the JIT
compiler reloads the fields of the array), checks the bounds of the loop and
then the bounds of `fetch` again. These are the first targets of M9.

**M9a, the first round of performance work** (each step measured
interleaved, with JFR to find where the time goes):

- The checks for an interrupt are off by default and counted per class when
  on (section 12, "Stopping a program").
- One comparison checks both bounds of an array index (`CluArray.index`):
  `i - low`, taken as an unsigned number, is below the size exactly when the
  index is in bounds, because the high bound of every array fits in the
  width of `int` (`ArrayOps.checkArray`). With 32-bit `int` the index stays
  an `int` (`fetchL32`, `storeL32`, `elementL32` and so on), which the JIT
  compiler handles better than a `long`: in a Java model of
  `Peaceful_chess_queen_armies` the checks cost 19 s instead of 26 s, against
  17 s without any check. `AggregateOpsTest.boundsAtTheEdges` checks fetch,
  store and the element loop with bounds at both ends of the range of `int`
  against results computed in the test, since both back ends share the
  array class.
- Operators on `int` constants, such as `2**14` in an equate of `bigint`,
  are computed when the IR is made (`Lower.intConstant`), as `real`
  constants already were; an expression whose computation signals is left
  to the program. Before, `bigint` spent most of its time in `int$power`.
- Division and remainder by a constant above zero need no call: a shift or
  a mask for a power of two, `Math.floorDiv` and `Math.floorMod` otherwise
  (neither `zero_divide` nor `overflow` can happen, and the quotient of
  `int` is the floor then). `PrimOpsTest` covers such constants, among them
  1, 2, 7, `2**14`, a negative one and zero.

After M9a, measured as after M4 (median and range of 3 rounds, 2 for the
last three programs; every output equal to the golden output):

| Program | Reference | Bytecode back end | Ratio |
|---|---|---|---|
| a program that prints one line | 0.01 s | 0.34 s (0.33–0.38) | |
| `Amicable_pairs` | 1.12 s (1.11–1.12) | 0.91 s (0.90–0.91) | 0.81 |
| `Cut_a_rectangle` | 1.55 s (1.54–1.56) | 0.88 s (0.88–0.92) | 0.57 |
| `Pancake_numbers` | 1.09 s (1.08–1.09) | 1.11 s (1.09–1.13) | 1.02 |
| `Pierpont_primes` | 1.02 s (1.00–1.03) | 1.13 s (1.12–1.22) | 1.11 |
| `Factorial_primes` | 0.57 s (0.57–0.59) | 0.87 s (0.81–0.88) | 1.53 |
| `Legendre_prime_counting_function` | 0.40 s (0.40–0.40) | 0.54 s (0.54–0.54) | 1.37 |
| `Paraffins` | 2.79 s (2.77–2.83) | 2.06 s (2.05–2.06) | 0.74 |
| `Recaman_s_sequence` | 16.8 s (16.8–16.8) | 8.9 s (8.9–8.9) | 0.53 |
| `Peaceful_chess_queen_armies` | 26.3 s (26.3–26.4) | 49.8 s (49.7–49.9) | 1.89 |
| `Chowla_numbers` | 37.3 s (35.9–38.6) | 18.9 s (18.9–19.0) | 0.51 |

The programs that run for less than a second are behind by the start: about
0.3 s for the JVM, the front end and the code generation, of which an AOT
cache of JDK 25 saves a third (one that a run of a program of one line made:
0.23 s instead of 0.33 s). The cache depends on the path of the jar and on
the JDK, so it belongs to a start script, not to the jar:

```
java -XX:AOTCacheOutput=clu.aot -jar clu-jvm.jar hello.clu    # once
java -XX:AOTCache=clu.aot -jar clu-jvm.jar program.clu
```

`Peaceful_chess_queen_armies` was the open case; M9b found the causes.

**M9b, the second round.** Java models of the generated code had missed the
cause of `Peaceful_chess_queen_armies` twice, so this round ran the generated
class itself from a Java harness, next to a Java transcript of it over the
same runtime classes: the generated class took 2.6 s, the transcript 1.6 s.
Changing the transcript one feature at a time then found:

- **The shape of the counted loop.** The generator emitted
  `if i > b goto end; top: body; if i = b goto end; i := i + 1; goto top`,
  with the back edge after the test at the top. C2 did not compile that as a
  counted loop, and the inner loops of the routine suffered with it (the
  transcript with that shape: 2.3 s instead of 1.6 s). The back edge now
  goes to the test, as in a Java `for` loop; the test then always holds,
  and the exit at `i = b` before the increment stays, so the counter still
  cannot overflow. A `long` counter would have been as fast with 32-bit
  `int`, but not with 64-bit `int`. The program went from 50 s to 28 s.
- **Overflow checks of counters.** In
  `if q.board[v] = 0 then attacked := attacked + 1 end` the JIT compiler
  turns an unchecked increment into a conditional move, but the checked one
  (`Math.addExact`) keeps the branch, which costs whenever the condition is
  hard to predict: a plain Java version of the search took 11 s, with the
  one increment checked 22 s. `org.clu.ir.Counters` finds the increments
  that cannot overflow: the counter gets a constant k right before a loop
  that runs at most T times (`elements` and `indexes` of an array or
  sequence and `chars` of a string take the size once, T = 2^31 - 1;
  `from_to(a, b)` with a constant a, T = maxint - a + 1), every assignment
  to it in the body is `c := c + 1`, none in a nested loop, at most one on a
  path through the body (an `except` counts its body and a handler
  together), and k + T fits in `int`. The generator adds those without the
  check. `CounterTest` checks which increments keep the check in 23 cases,
  and runs each on both back ends with both widths, among them counters that
  do overflow. The program went from 28 s to 23 s.
- **Inlining of the runtime.** `CluArray.index32` was 36 bytes of bytecode,
  one over the size up to which HotSpot inlines a method at every call site
  (`MaxInlineSize`); a larger one is inlined only where the profile shows a
  hot call, and the profile of a call inside a small runtime method is
  shared by all its callers. The throw moved to a method of its own, as did
  the rare cases of `div` and `mod` (a divisor of zero or below) and of the
  checks of `bit` fields. For `Peaceful_chess_queen_armies` this changed
  nothing measurable, since the calls were hot enough, but it does not
  depend on the profile any more. `InlineSizeTest` keeps the runtime methods
  on the hot path of the generated code, and every runtime method they call
  outside a slow path, within the limit.

Records were not the cause: a transcript that reached the board through
`CluRecord` was as fast as one with the board in a field of its own, and so
was one with the handlers of the routine.

After M9b the benchmark set grew to every golden case for which the
reference took a second or more when the golden output was made, and that
needs no input file: 39 programs. Measured interleaved as before, median and
range of 3 rounds (2 for the nine programs that run longer than 10 s), the
bytecode back end timed around `java` with the start included, the
reference with `-opt`; every output is equal to the golden output.
`Anagrams` is left out (it reads a word list that the set does not have),
and the programs are ordered by the time of the reference, which is much
shorter for many of them than the time recorded with the golden output:

| Program | Reference | Bytecode back end | Ratio |
|---|---|---|---|
| a program that prints one line | 0.01 s (0.01–0.01) | 0.37 s (0.36–0.39) | |
| `JSON_pointer` | 0.01 s (0.01–0.02) | 0.48 s (0.47–0.49) | 60.00 |
| `Schieber-Vishkin_algorithm` | 0.01 s (0.01–0.02) | 0.51 s (0.51–0.52) | 51.20 |
| `Closest-pair_problem` | 0.13 s (0.12–0.14) | 0.68 s (0.65–0.70) | 5.33 |
| `Latin_Squares_in_reduced_form_Randomizing_using_Jacobson_and_Matthews_technique` | 0.16 s (0.15–0.16) | 0.73 s (0.72–0.76) | 4.64 |
| `Check_Machin-like_formulas` | 0.23 s (0.21–0.24) | 0.71 s (0.69–0.80) | 3.16 |
| `N-smooth_numbers` | 0.34 s (0.33–0.36) | 0.72 s (0.71–0.76) | 2.16 |
| `Anaprimes` | 0.39 s (0.36–0.41) | 0.86 s (0.81–0.86) | 2.21 |
| `Legendre_prime_counting_function` | 0.42 s (0.41–0.45) | 0.57 s (0.56–0.57) | 1.36 |
| `Extensible_prime_generator` | 0.43 s (0.43–0.47) | 0.73 s (0.72–0.73) | 1.68 |
| `Fermat_pseudoprimes` | 0.44 s (0.42–0.46) | 0.52 s (0.52–0.55) | 1.18 |
| `Lychrel_numbers` | 0.49 s (0.48–0.54) | 0.80 s (0.80–0.82) | 1.63 |
| `Multiplicative_order` | 0.54 s (0.51–0.57) | 1.05 s (1.03–1.06) | 1.95 |
| `Factorial_primes` | 0.63 s (0.62–0.78) | 0.88 s (0.87–0.98) | 1.40 |
| `Minimum_multiple_of_m_where_digital_sum_equals_m` | 0.84 s (0.84–0.86) | 0.70 s (0.69–0.73) | 0.83 |
| `Disarium_numbers` | 0.93 s (0.93–0.95) | 0.62 s (0.61–0.64) | 0.66 |
| `Vampire_number` | 1.06 s (1.05–1.20) | 0.93 s (0.88–0.99) | 0.88 |
| `Pseudo-random_numbers_Combined_recursive_generator_MRG32k3a` | 1.06 s (1.00–1.08) | 0.95 s (0.95–0.96) | 0.89 |
| `Pierpont_primes` | 1.06 s (1.03–1.08) | 1.23 s (1.21–1.29) | 1.15 |
| `Amicable_pairs` | 1.18 s (1.16–1.33) | 0.97 s (0.96–1.00) | 0.83 |
| `Pancake_numbers` | 1.20 s (1.12–1.37) | 1.17 s (1.14–1.20) | 0.98 |
| `Earliest_difference_between_prime_gaps` | 1.56 s (1.53–1.58) | 2.22 s (2.16–2.25) | 1.42 |
| `Cut_a_rectangle` | 1.62 s (1.59–1.66) | 1.08 s (1.02–1.09) | 0.67 |
| `Numbers_with_equal_rises_and_falls` | 1.83 s (1.77–1.91) | 1.10 s (1.09–1.22) | 0.60 |
| `Composite_numbers_k_with_no_single_digit_factors_whose_factors_are_all_substrings_of_k` | 2.03 s (1.94–2.27) | 1.69 s (1.55–1.74) | 0.83 |
| `Numbers_k_such_that_the_last_letter_of_k_is_the_same_as_the_first_letter_of_k_1` | 2.14 s (2.08–2.33) | 0.88 s (0.83–0.91) | 0.41 |
| `Universal_Turing_machine` | 2.46 s (2.43–2.58) | 2.48 s (2.47–2.51) | 1.01 |
| `Forbidden_numbers` | 2.75 s (2.70–2.92) | 1.01 s (1.00–1.03) | 0.37 |
| `Paraffins` | 2.94 s (2.93–3.00) | 2.31 s (2.25–2.33) | 0.78 |
| `Four_is_the_number_of_letters_in_the` | 3.01 s (3.00–3.17) | 1.93 s (1.84–1.97) | 0.64 |
| `Aliquot_sequence_classifications` | 8.62 s (8.59–8.66) | 3.62 s (3.54–3.71) | 0.42 |
| `Recaman_s_sequence` | 17.5 s (17.5–17.5) | 8.69 s (8.46–8.93) | 0.50 |
| `Summarize_and_say_sequence` | 20.9 s (20.9–21.0) | 3.73 s (3.52–3.94) | 0.18 |
| `Peaceful_chess_queen_armies` | 27.1 s (27.0–27.1) | 20.5 s (20.5–20.5) | 0.76 |
| `Super-d_numbers` | 29.5 s (28.9–30.1) | 7.05 s (6.99–7.12) | 0.24 |
| `Chowla_numbers` | 38.5 s (38.1–38.8) | 16.8 s (16.6–16.9) | 0.44 |
| `Self-describing_numbers` | 50.7 s (50.7–50.8) | 5.84 s (5.75–5.93) | 0.12 |
| `Radical_of_an_integer` | 58.9 s (54.6–63.1) | 50.0 s (49.6–50.4) | 0.85 |
| `Arbitrary-precision_integers_included` | 69.2 s (66.8–71.6) | 42.9 s (42.7–43.1) | 0.62 |

The geometric mean of the ratio is 1.10 over all 38 programs, and 0.59 over
the 23 for which the reference takes a second or more; the back end is
faster on 22 of the 38. Below a second the start of about 0.37 s decides:
two programs that the reference finishes in 0.01 s take half a second.

| Milestone | Content |
|---|---|
| M0 | IR, lowering for a first subset, IR verifier; `Gen` skeleton with the size measurement from day one; `CluLoader`, launcher, `--backend=jvm` |
| M1 | procedures, `int`/`bool`/`char`/`string`/`real`, assignments, `if`, `while`, counted `for`, `stream` output: the simplest golden cases |
| M2 | signals with the status ABI, `except`, `exit`, `resignal`, `failure`, overflow and division checks |
| M3 | arrays, sequences, records, structs, oneofs, variants, `tagcase`; hoisting and inline checks |
| M4 | user iterators: cloned callbacks with body classes, inlining of small iterators; built-in iterators |
| M5 | clusters, `own` variables, `up`/`down`/`cvt`, procedure and iterator values, several results |
| M6 (after M7) | M6a compiled units: classes made from their keys, two realms, `--compile`, compiled sets with interfaces and sources, checks when linking; M6b the CLU-written parts of the library compiled at build time |
| M7 | the whole library without the bridge: M7a operations without operations of type parameters, M7b the generic operations and `istream`, M7c `any`/`force`, dates, removal of the bridge |
| M8 | cutting in rounds, stress modes; all golden cases green on both back ends; `--backend=jvm` becomes the default |
| M9 | performance work driven by the benchmark set: range facts, constant-operand checks, loop versions, string building |
| M10 | debug mode and the `CLU 1` text; then the DAP adapter with its own plan. The language server came first, see `language-server.md` |

## 15. Open questions

- Whether inlining iterators pays off at all (section 7, measured in M4: not
  in the shapes tried), where its size limit would lie, and whether recursive
  iterators can be inlined one level deep.
- `int` with 64 bits: how often loop counters can stay `int`.
- Repeated `s := s || x` builds strings in quadratic time. A rope or a builder
  representation behind `string` would help, but must keep `string` an
  immutable value.
- Startup with a custom loader against an `invokedynamic` design that lets the
  AOT cache hold program classes (section 6).
- How often Rosetta programs signal. Instrumenting the interpreter would show
  which signals are hot in practice and confirm the status ABI.

## Appendix A. Prototype measurements

**Setup:**
- Hand-written Java in the shape the generator would produce. The irreducible
  generator was written with the ClassFile API.
- JDK 25.0.5 (Zulu), Windows 10, 12 logical processors, `-Xms1g -Xmx1g`,
  default G1.
- One JVM per measurement: one second of warm-up, then 15 repetitions; the
  value is the median nanoseconds per element (per call for signals).
- Allocation is measured with `ThreadMXBean.getThreadAllocatedBytes`.
- All variants of a benchmark compute the same checksum.

**Interleaving:** another workload ran on the machine at the same time, so the
variants ran interleaved:
- 9 rounds, every configuration once per round, with a changing starting
  configuration and every other round reversed;
- results as the median of the per-round ratio to the group's reference.
  Absolute times varied by up to 2x between rounds; the ratios varied less.
- Groups whose ratio spread exceeded 25 % were measured again with 15 rounds
  (A.1 flat iterators, A.3). The other workload was heavier during this second
  pass, and the spread did not shrink. The medians of the two passes agree to
  within about 0.2. The decisions rest only on differences much larger than
  that (factors of 1.5 to 25). They were not run again on an idle machine:
  the benchmarks of the generated code (section 14) confirm the decisions
  directly.

### A.1 Iterators

The iterator `pairs(n)` yields every `(i, j)` with `1 <= i < j <= n` from two
nested `while` loops (n = 1000, half a million elements per loop). The loop
body is `s := s * 31 + (i ^ j) + k`. With k > 1, k different loops use the
same iterator in turn.

Ratios to the inlined loop; first pass (9 rounds) / second pass (15 rounds).
No variant allocates.

| Variant | 1 loop | 3 loops | 8 loops |
|---|---|---|---|
| iterator inlined (reference) | 1.00 | 1.00 | 1.00 |
| generator, structured as javac would compile it | 1.11 / 1.10 | 1.38 / 1.19 | 1.33 / 1.46 |
| generator, entry switch into the inner loop | 1.90 / 1.70 | 2.21 / 2.02 | 2.07 / 2.07 |
| callback, shared iterator method | 1.07 / 1.09 | 5.01 / 3.77 | 4.14 / 4.05 |
| callback, iterator cloned per loop | 1.08 / 1.05 | 1.24 / 1.22 | 1.33 / 1.29 |

The inlined loop takes about 0.9–1.0 ns per element.

The tree iterator yields the values of a perfect binary tree of depth 18
(262,143 nodes) in order, recursively. Reference: a hand-written recursive
walk.

| Variant | 1 loop | 8 loops | bytes/element |
|---|---|---|---|
| recursive walk (reference) | 1.00 | 1.00 | 0 |
| generator, one object per level | 23.3 | 19.9 | 64 |
| callback, shared iterator method | 1.22 | 1.86 | 0 |
| callback, iterator cloned per loop | 1.12 | 1.19 | 0 |

### A.2 Signals

A procedure returns `x / 2` for even `x` and signals `not_found` for odd `x`;
the caller handles the signal. Not inlined: `-XX:CompileCommand=dontinline`
on the callee and the intermediate routines. With three frames, the two
intermediate routines resignal and carry the handler that turns other
exceptions into `failure`.

| Variant | ns/call, 1 frame | ratio | ns/call, 3 frames | ratio |
|---|---|---|---|---|
| no signal | 2.08 | 1.00 | 3.84 | 1.00 |
| exception, new | 59.9 | 30.1 | 157.3 | 40.3 |
| exception, preallocated | 56.3 | 26.7 | 145.9 | 37.9 |
| status field | 2.29 | 1.25 | 5.54 | 1.35 |
| exception, inlined | 4.23 | 2.10 | — | — |

### A.3 Overflow checks

`s := s + a[i]` over 65,536 small values, checked as listed. Ratios to the
unchecked loop (about 0.25–0.3 ns per element, vectorized by C2); first pass /
second pass.

| Variant | `int` | `long` |
|---|---|---|
| unchecked (reference) | 1.00 | 1.00 |
| `Math.addExact`, one handler around the loop | 1.06 / 1.02 | 1.08 / 1.25 |
| xor test | 1.51 / 1.48 | 1.64 / 1.48 |
| widen to `long`, compare with the `int` value | 2.08 / 2.11 | — |
| `s := (s & 0xFFFFF) * 31 + a[i]` with `multiplyExact` + `addExact` | 3.94 / 3.99 | — |
| the same with widening | 4.23 / 4.12 | — |

For the multiply-add both checks cost about the same; the multiplication
dominates.

### A.4 Several results

`q, r := divmod(x, 7)` in a loop. Reference: the second result in a static
field, callee inlined.

| Variant | inlined | not inlined | bytes/call, not inlined |
|---|---|---|---|
| second result in a static field | 1.00 | 2.35 | 0 |
| result object | 1.03 | 4.48 | 24 |

When the callee is inlined, escape analysis removes the result object. When it
is not, the object costs twice the time and allocates.
