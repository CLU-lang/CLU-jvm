# Separate compilation

How programs of several source files and CLU libraries work in this
implementation: on the interpreter, which checks and runs all units from
source, and on the bytecode back end, which can also use units compiled ahead
of time. `README.md` shows the command line; this document gives the model and
the reasons for it.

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
`pclu -opt -compile …` and `plink -opt -o p *.o`. They fix the semantics this
implementation keeps, and show where it is stricter on purpose.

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

## 2. Units and the global name space

- A **unit** is one source file: a `.clu` file (modules with implementations)
  or a `.spc` file (headings only).
- Module names form **one flat name space**, as in CLU. There are no packages.
- Two units that define the same module are an **error** ("duplicate
  definition of X, also defined in FILE"). PCLU accepts this silently (1.3);
  the port is stricter on purpose, as it is with other leniencies of PCLU.
- A user module hides a module of the bundled library with the same name. Many
  solutions define their own `random`, and the bundled library has one. The
  port does not warn about it.
- **Equates are local to their file**, as in PCLU (1.3). Shared equates come
  from `# include` of `.equ` files.
- The program is the unit given as the program on the command line. It must
  define `start_up`; library units must not. Without a program unit (for
  `--interface` and in the language server) `start_up` in a library unit is
  allowed.
- Modules of different units may refer to each other in both directions, and
  no order of files is required, unlike PCLU's `spec` before `compile`.
  `Sema.analyze(List<Unit>, ...)` collects all units and checks them in phases
  (type parameters, requirements of clusters, headings, bodies), each phase for
  all units before the next. Every unit has a file scope for its equates.
- An interface unit is read after the other units. A module that also has an
  implementation is not entered into the name space again: every use refers to
  the implementation, and the interface is compared with it (parameters, type,
  exported operations, `where` clauses), with `cvt` and the name of the cluster
  counting as the same type.
- A module that has only an interface is accepted by `--check`. Running such a
  program stops before `start_up`, with exit status 1 and the list of the
  missing modules ("no implementation for: ..."), instead of failing at the
  first call.

## 3. Interface format

An interface is a `.spc` file in canonical form, written by
`clu --interface FILE.clu` (`sema/InterfaceWriter.java`), the counterpart of
PCLU's `spec` and `dump`:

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
- Clusters get `rep = any`, which PCLU requires (1.3), so PCLU reads the file
  with `spec`; the oracle harness checks that it does for every interface it
  writes. The interface stored with a compiled unit has the real
  representation instead (section 4).
- Operations that a cluster does not export, `own` variables and bodies are not
  part of the interface.
- The header carries the format version, the `int` width and a hash. The hash
  covers each module with its parameters, type and requirements, sorted by
  module name. It does not depend on the names of formal arguments, so renaming
  one does not change it, but it does depend on the names of type parameters.
- Clients are type-checked against interfaces only, never against bodies.
- An interface names the width of `int` it was written for and cannot be used
  with the other width. Its hash is not checked when a `.spc` unit is read; it
  is checked for compiled units when they are linked (section 5).

## 4. Parameterized modules and specialization

The bytecode back end generates specialized code for each instance of a
parameterized module. Separate compilation must not break CLU's semantics,
which the probes in 1.3 confirm:

1. **One instance per instantiation per program run.** For a module `m` and
   canonical arguments `a`, there is exactly one `m[a]`. Its own variables, its
   rep and its type identity hang on it.
2. Instantiations happen in any unit. `tick[int]` in unit A and in unit B is
   the same instance.
3. Instantiation can be unbounded (polymorphic recursion), so the full set of
   instances is not known before the program runs.

So a unit must not carry private specialized copies of another unit's modules:
they would duplicate own variables and split type identity. And a
whole-program step that generates every instance before the run cannot handle
point 3.

**How it is done:**
- The interpreter makes one copy of a routine per combination of actual
  parameters, cached by routine and cluster arguments, each with its own `own`
  storage.
- The bytecode back end names every instance by a canonical key, and the class
  loader of the program creates the class of a key when the JVM first resolves
  its name (`docs/bytecode-backend.md` section 5). A class found compiled ahead
  of time is taken instead, and since the class name is the key, a compiled and
  a generated instance can never both exist.
- A compiled unit carries its classes, its interface and its source. A class
  that a compiled unit does not hold, such as an instance of one of its
  parameterized modules for a type of another unit, is made from the stored
  source, which the front end analyzes again when needed. A serialized
  intermediate form was planned first; the source does the same with no format
  to version.
- Values of structural types (`record`, `struct`, `oneof`, `variant`, `array`,
  `sequence`) have one runtime representation that does not depend on the
  unit (`CluRecord`, `CluOneof`, `CluArray`, `CluSeq`). `struct[hi, lo: int]`
  written in two units is one type.
- Class names are injective and safe on file systems that ignore case:
  `random` and `Random` do not collide as class files on Windows.

## 5. Consistency

- Every compiled unit records the width of `int`, the version of the
  implementation that compiled it, the hash of its own interface and the
  hashes of the interfaces of the units it refers to. The hash of a compiled
  interface covers the representations of its clusters, because compiled code
  depends on them.
- When the program is linked, a unit of another width or version, two units
  with one name, two programs, a missing unit and a unit compiled against
  another interface of a unit it uses are rejected, each with a message that
  names the unit to compile again. This is the check PCLU lacks (1.3, last
  probe).
- All units of a program use the same `int` width; mixing is an error when
  checking and when linking.
- Units given as source are checked together, so a mismatch among them cannot
  arise. A `.spc` unit is compared with the `.clu` unit that implements it, if
  both are given.

## 6. Command line

```
clu [options] <program.clu> [arguments of the program]
clu --lib PATH ... <program.clu>                    with library units
clu --interface FILE.clu                            print the interface of a unit
clu --compile OUT [--lib PATH]... FILE.clu...       compile units to a directory or .jar
clu --lib OUT ... <program.jar>                     run a compiled program
```

- `--lib` takes a `.clu` file, a `.spc` file, a directory (all `*.clu` and
  `*.spc` files in it, not recursive), or a directory or `.jar` file of
  compiled units; it may be repeated. The `--lib` units of `--compile` are
  used for checking but not written.
- Library units given as source are checked with the program and run with it.
- Diagnostics name the file they belong to. `# include` resolves relative to
  the including file.

## 7. Testing

- **Golden cases with several files** (`testdata/golden-units`,
  `testdata/golden64-units`): a case directory holds `src.clu` and a `lib/`
  directory with library units. The reference output is produced with PCLU by
  compiling the library units first and the program last in one session
  (`pclu -opt -compile lib/a lib/b src`), then `plink`. On the Java side the
  case runs as `clu --lib lib src.clu`, and on the bytecode back end also with
  the library units or all units compiled ahead of time.
- **Reject cases** (`testdata/units-reject`): duplicate module names across
  units, `start_up` in a library unit, a client that does not match a `.spc`,
  mixed `int` widths, a missing implementation.
- **Interface tests:** the canonical interface of each library unit is
  compared with a stored `.spc`, and PCLU must accept that `.spc` with `spec`
  and compile the program against it.
- **Real libraries:** CLU-word32 and CLU-digest (oracle repository,
  `libraries/`) are tested against outputs computed in Python (`word32_ops`,
  `digest_vectors`) and used by seven solutions. A program names its libraries
  in a `libs.txt` file; this is a convention of the test scripts only, the
  command line takes the files with `--lib`.

## 8. Language server

The language server (`docs/language-server.md`) analyzes an open file
together with the library units of the setting `clu.libraries`, the
counterpart of `--lib`; `LibraryFiles` expands the names for both. The text of
an open file takes precedence over the file on disk, also for `# include`
files. The whole set is checked again after a change, which takes a few
milliseconds; an incremental scheme (recheck the users of a unit only when its
interface hash changes) is left for when measurements ask for it. Go to
definition and find references work across the units of the set.

## 9. The bundled library and the width of `int`

The library modules written in CLU are compiled at build time like compiled
units that every program uses (`docs/bytecode-backend.md` section 5). The
library is checked once, with 32-bit options, also for a program with a 64-bit
`int` (`sema/Library.java`). This is correct, because the library means the
same at both widths:
- the width enters the check only through the range of integer literals, and
  that range is narrower at 32 bits;
- the checker does not fold the constants of the library; the lowered program
  computes them, with its own width.

`LibraryWidthTest` checks the library at 64 bits and compares the denotation
of every equate with the one at 32 bits.

## 10. Open questions

- Should the port warn when a user module hides a bundled library module?
  Today it is silent.
- The hash in the header of a `.spc` unit is not checked when it is read.
