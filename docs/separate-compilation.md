# Separate compilation: design draft

Status: draft. Nothing in this document is implemented yet.

This document fixes the model for programs that consist of several source
files and for CLU libraries. It covers the interpreter now and the bytecode
compiler later. It is written so that the bytecode compiler can generate
specialized code for parameterized modules without changing the model.

## 1. Background

### 1.1 CLU

A CLU program is a collection of modules: procedures, iterators and clusters.
Each module has an interface specification. For a procedure or iterator it is
the heading; for a cluster it is the cluster heading together with the
headings of the operations it exports. Clients see only the interface. Modules
are compiled separately, and the compiler type-checks calls into other modules
against their interfaces, which it keeps in a library.

### 1.2 PCLU

PCLU implements this with a *type library* inside the compiler
(`doc/pclu.tex` of the reference implementation, section "How the compiler
works"):

- The type library starts with the specifications of the built-in modules.
  Specifications get into it in three ways: `spec`, `check` or `compile` of a
  `.clu` file; `spec` of a `.spc` file (headings without implementations); and
  `merge` of a `.lib` file written earlier with `dump`.
- Equates shared between files live in `.equ` files and are read into a
  compilation environment with `-ce`, or brought in with `# include`.
- Each file is compiled to an object file; `plink` links them.
- The compiler cannot tell an interface change from an implementation change.
  The manual's makefile requires an explicit `make library` after an interface
  changes.

### 1.3 PCLU behavior, probed

These probes ran on the 32-bit reference build, with
`pclu -opt -compile …` and `plink -opt -o p *.o`.

| Probe | Result |
|---|---|
| A top-level equate `limit = 5` in `a.clu`, used in `b.clu`, both compiled in one session | Error in `b.clu`: `limit` is undefined. **Equates are local to their file.** |
| A library `.clu` compiled, then the client compiled with no specification of the cluster | Error `specifications for counter$create missing`; no object file. |
| Library and client compiled in one session, library first | Works. |
| A `.spc` for a cluster without `rep` | Error `REP undefined`. **A specification cluster needs `rep = any`**, as in PCLU's own `lib/*.spc`. |
| The same `.spc` with `rep = any`, and a client with a type error | The error is reported against the specification. |
| The same procedure name defined in two files, both linked | **No diagnostic from `pclu` or `plink`.** In both link orders the call used the definition in the caller's own file. |
| `depth = proc [t: type] (n: int)` that calls `depth[array[t]](n - 1)` | Compiles and runs (`depth[int](5)` = 5). **Polymorphic recursion is allowed.** |
| `own` variable in `tick = proc [t: type]`, called as `tick[int]` from two files and as `tick[bool]` | `tick[int]` shares one counter across files, `tick[bool]` has its own. **Own variables exist once per instantiation per program.** |
| Client compiled against `half = proc (int) returns (int)`, library then changed to `returns (string)` and relinked | Links and prints garbage (`1475824976`). **There is no consistency check.** |

The Java interpreter gives the same results for the probes that fit in one
file (polymorphic recursion, own variables per instantiation).

## 2. Current state of the Java port

- `Main` accepts one source file. The first argument that is not an option is
  the file; every later argument goes to the program
  (`cli/Main.java:63-80`).
- `Sema.analyze` checks one `ParseResult` in a new `GLOBAL` scope under the
  library scope (`sema/Sema.java:25-34`). The program's top-level equates are
  declared in that `GLOBAL` scope.
- `Library` already checks several files together: it collects all of them,
  then checks each one (`sema/Library.java:49-70`). Library `.clu` files get a
  scope of their own for equates. Specification routines (`builtin.spc`) are
  implemented in Java and dispatched by name (`interp/Interpreter.java:131-147`,
  `interp/Builtins.java`).
- A program module hides a library module of the same name
  (`SemaTest.programsCanRedefineLibraryNames`). Library code keeps binding to
  its own modules.
- The interpreter lowers **one copy per instantiation**. Copies are cached by
  (routine, cluster arguments, routine arguments) and by (cluster, arguments),
  and each copy has its own `own` storage (`interp/Interpreter.java:169-230`).
  This is the same model as the specialization planned for the bytecode
  compiler (section 5).
- Runtime values of selector types are generic (`CluRecord`, `CluOneof`), and
  arrays and sequences are `CluArray` and `CluSeq`. None of them is tied to a
  source file.
- Diagnostics carry their `SourceText` (`diag/Diagnostic.java`), so reports for
  several files already work, as they do for include files.

## 3. Units and the global namespace

- A **unit** is one source file: a `.clu` file (modules with implementations) or
  a `.spc` file (headings only).
- Module names form **one flat namespace**, as in CLU. There are no packages.
- Two user units that define the same module name are an **error** ("duplicate
  definition of X, also defined in FILE"). PCLU accepts this silently (1.3);
  the port is stricter on purpose, the same way it handles other PCLU
  leniencies.
- A user module still hides a module of the bundled library. Many solutions
  define their own `random`, and the bundled library has one.
- **Equates are local to their file**, as in PCLU (1.3). Shared equates come
  from `# include` of `.equ` files, which keeps working as it does now.
- The main program is the unit given as the program on the command line. It
  must define `start_up`. Library units must not.
- Modules of different units may refer to each other in both directions.
  Checking always proceeds in two phases:
  1. collect the headings of all units (and the interfaces of compiled
     libraries);
  2. check the bodies.
  No order of files is required, unlike PCLU's `spec` before `compile`.

## 4. Interface format

An interface is a `.spc` file in canonical form:

```
% CLU interface 1
% int-bits: 32
% interface-hash: sha256:6f1c…
counter = cluster is create, bump
    rep = any
    create = proc () returns (cvt)
        end create
    bump = proc (c: cvt) returns (int)
        end bump
    end counter

tick = proc [t: type] () returns (int)
    end tick
```

- It contains every module of the unit: cluster headings with the export list
  and the headings of the exported operations, routine headings with type
  parameters, `where` clauses, `returns`, `yields` and `signals`.
- Equates are expanded. The interface uses no names except module names and
  built-in types, so it does not depend on equates or include files.
- Clusters get `rep = any`, which PCLU requires (1.3). PCLU can read the file
  with `spec`, and the port reads it as a unit without implementations.
- Operations that a cluster does not export, `own` variables and bodies are
  not part of the interface.
- The header comment carries the format version, the `int` width and a hash.
  The hash is computed over the canonical text without the header and without
  formal argument names, so renaming an argument does not change it.
- Clients are type-checked against interfaces only, never against bodies.

`clu --interface FILE.clu` writes this text (section 7). It is the counterpart
of PCLU's `spec` + `dump`.

## 5. Parameterized modules and specialization

The bytecode compiler will generate **specialized code** for each
instantiation of a parameterized module. Separate compilation must not break
CLU's semantics, which the probes in 1.3 confirm:

1. **One instance per instantiation per program run.** For a module `m` and
   canonical arguments `a`, there is exactly one `m[a]`. Its own variables, its
   rep and its type identity hang on it.
2. Instantiations happen in any unit. `tick[int]` in unit A and in unit B is
   the same instance.
3. Instantiation can be unbounded (polymorphic recursion), so the full set of
   instances is not known before the program runs.

It follows that a unit **must not** carry private specialized copies of
another unit's modules: they would duplicate own variables and split type
identity. A whole-program step that generates every instance before the run
cannot handle point 3.

### Target model: specialization at run time

`docs/bytecode-backend.md` (section 6) works this model out for the
bytecode back end: the instance registry becomes a class loader that creates
instance classes from their canonical names.

- The runtime keeps a **JVM-wide instance registry**, keyed by (module,
  canonical type arguments). It creates each specialized instance once, with
  its own variables, and caches it. This is the bytecode counterpart of the
  interpreter's instance caches.
- A call site of a parameterized module is an `invokedynamic` instruction.
  The canonical type arguments are static arguments of its bootstrap method,
  as constants (dynamic constants for types). On first execution the bootstrap
  method asks the registry for the instance and links the call site to it. In
  a specialized body, type arguments are known constants, so nested
  instantiations are linked the same way.
- The specializer works from a **checked intermediate form** of the module:
  the typed tree after semantic analysis, serialized in a versioned format.
  A compiled library carries:
  - the interface (section 4), as a class-file attribute;
  - bytecode for modules without type parameters;
  - the intermediate form of each parameterized module, as a class-file
    attribute.
- Type checking of clients sees only the interface. Only the specializer reads
  the intermediate form. The rule "the implementation is invisible to clients"
  still holds for checking. The intermediate form becomes part of the binary
  format and gets a version of its own.
- A build step may pregenerate the instances it can find for a program, as an
  optimization. The registry stays the only authority, so pregenerated and
  runtime-generated instances cannot coexist for the same key.

### Structural types

`record`, `struct`, `oneof`, `variant`, `array` and `sequence` are structural:
`struct[hi, lo: int]` written in two units is one type. Their runtime
representation must not depend on the unit. Either a generic representation
(as now) or classes that the runtime creates once per canonical type, for
example as hidden classes through the same registry. A unit never defines its
own class for a structural type.

### Names on the JVM

Each module maps to a class under a fixed package for user code, separate from
`org.clu.rt`. The mapping must be injective and safe on file systems that
ignore case: `random` and `Random` must not collide as class files on Windows.

## 6. Consistency

- Every compiled unit records the interface hash and `int` width of each
  interface it was checked against. The runtime checks them when it links a
  unit and reports a mismatch with both file names. This is the check PCLU
  lacks (1.3, last probe). As built (M6a of the bytecode back end): a unit
  records the hashes of the interfaces of the units it refers to, not of all
  units it was compiled with; the hash of a compiled interface covers the
  representations of its clusters, because compiled code depends on them; and
  each unit records the version of the implementation that compiled it.
- All units of a program use the same `int` width. Mixing is an error when
  checking and when linking.
- In the interpreter, all units are checked together from source, so a
  mismatch cannot arise. A `.spc` unit given with `--lib` is checked against
  the `.clu` unit that implements it, if both are given.

## 7. Command line

The current form stays valid:

```
clu [options] <program.clu> [arguments of the program]
```

New options:

```
  --lib PATH        a library unit: a .clu file, a .spc file, or a directory
                    (all *.clu and *.spc files in it, not recursive);
                    may be repeated
  --interface FILE  print the canonical interface of FILE (a .clu file) and
                    exit; the units given with --lib are used for checking
```

- Library units are checked with the program. `.clu` library units are run
  with it.
- A module that has only a `.spc` heading and no implementation is accepted by
  `--check`. Running such a program fails before `start_up`, with exit status 1
  and a list of the missing modules, instead of failing at the first call.
- Diagnostics name the file they belong to. Exit statuses are unchanged.
- `# include` keeps resolving relative to the including file.

With the bytecode back end, units can be compiled ahead of time
(`docs/bytecode-backend.md` section 6, "Compiled units"):

```
clu --compile OUT [--lib PATH]... FILE.clu...   compile units to a directory or .jar
clu --lib OUT ... <program.clu>                 run against compiled units
clu --lib OUT ... <program.jar>                 run a compiled program
```

`--lib` takes a directory or `.jar` file of compiled units as well as source
units. The `--lib` units of `--compile` are used for checking but not
written.

## 8. Testing

- Golden cases with several files: a case directory holds `src.clu` and a
  `lib/` directory with library units. The reference output is produced with
  PCLU by compiling the library units first and the program last in one
  session (`pclu -opt -compile lib/a lib/b src`), then `plink`. On the Java
  side the case runs as `clu --lib lib src.clu`.
- Reject cases: duplicate module names across units, `start_up` in a library
  unit, a client that does not match a `.spc`, mixed `int` widths, a missing
  implementation.
- Interface tests: the canonical interface of each library unit is compared
  with a stored `.spc`, and PCLU must accept that `.spc` with `spec`.
- Real libraries: CLU-word32 and CLU-digest (oracle repository,
  `libraries/`) are tested against outputs computed in Python
  (`word32_ops`, `digest_vectors`) and used by seven solutions, whose output
  did not change when they moved to the libraries. A program names its
  libraries in a `libs.txt` file; this is a convention of the test scripts
  only, the command line takes the files with `--lib`.

## 9. Language server

The language server (`docs/language-server.md`) analyzes an open file
together with the library units of the setting `clu.libraries`, the
counterpart of `--lib`; `LibraryFiles` expands the names for both. The text of
an open file takes precedence over the file on disk, also for `# include`
files. The whole set is checked again after a change, which takes a few
milliseconds; an incremental scheme (recheck the users of a unit only when its
interface hash changes) is left for when measurements ask for it. Go to
definition and find references work across the units of the set.

## 10. Implementation steps

Steps 1 to 6 are done; the interpreter runs programs of several units, and the
bytecode back end runs them with units compiled ahead of time.

1. **Done.** A multi-unit API in `Sema` (`Sema.analyze(List<Unit>, ...)`,
   `Program`), modeled on `Library`: all units are collected, then checked in
   phases (parameters, requirements of clusters, headings, bodies), each phase
   for all units before the next. Every unit has a file scope for its
   equates.
2. **Done.** The `Interpreter` takes a `Program` and finds `start_up` in the
   program unit.
3. **Done.** `--lib` on the command line.
4. **Done.** Canonical interfaces: `InterfaceWriter`, `--interface`, `.spc`
   files as interface units, the interface hash.
5. **Done.** Golden and reject cases for several files
   (`testdata/golden-units`, `testdata/golden64-units`,
   `testdata/units-reject`). The oracle harness also checks that PCLU takes
   every written interface with `-spec` and compiles the program against it.
6. **Done** with the bytecode back end (M6a): compiled units with their
   interfaces and sources, the instance registry, classes made from their
   keys when the program runs, and the link-time consistency check. The
   facts of a unit are files next to its classes, not class-file attributes,
   and the intermediate form is the source. With M6b the library modules
   written in CLU are compiled at build time the same way: a program on the
   JVM is checked against their interfaces and takes their classes.

What the implementation decided beyond the sections above:

- `start_up` in a library unit is an error only if there is a program unit.
  `--interface` and a language server analyze units without one.
- An interface unit is read after the other units. A module that also has an
  implementation is not entered into the name space: every use refers to the
  implementation, and the interface is compared with it (parameters, type,
  exported operations, `where` clauses). `cvt` and the name of the cluster
  count as the same type in this comparison.
- The interface hash covers each module with its parameters, type and
  requirements, sorted by module name. It does not depend on the names of
  the arguments, but it does depend on the names of the type parameters.
- The hash is written but not yet verified when an interface is read; the
  `int` width is. Verifying the hash belongs to linking compiled libraries.
- Checking in phases found two gaps in the checker, both fixed: the
  requirements of a cluster were not known when a module earlier in the
  text (or in another file of the bundled library) used the cluster, and the
  `where` clause of a routine did not yet hold for the types in its own
  heading.

## 11. Open questions and known issues

- **Fixed:** a `real` equate that came from an include file crashed the
  interpreter, because `Lowerer.realConstant` read the literal from the text
  of the analyzed file instead of the include file. The lowerer now tracks the
  source text of the equate it translates
  (`InterpreterTest.realEquatesFromAnIncludeFile`). Several units will rely
  on the same rule: a span is only meaningful together with its source text.
- The bundled library is always checked with 32-bit options, even under
  `--int-bits=64` (`sema/Library.java`). With units checked per width, the
  library should follow the program's width.
- **Fixed:** a cluster's `where` requirements were computed only when its
  body was checked. They are now computed in a phase of their own, before the
  headings of the routines (`Checker.clusterRequirements`).
- Should the port warn when a user module hides a bundled library module?
  Today it is silent.
- The serialized intermediate form for specialization needs its own design
  once the bytecode compiler starts: which tree, how types and constants are
  encoded, and how it is versioned.
