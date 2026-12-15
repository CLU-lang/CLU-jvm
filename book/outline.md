# Programming in CLU: outline

Working outline. The book teaches CLU as defined by the CLU Reference
Manual (Liskov et al., 1981) to a programmer with a few years of experience
in Java or C#. It is complete: everything needed to write CLU programs is in
it, including the whole library, so the reader need not look anything up
elsewhere. There are no exercises.

## Conventions

- Every example is a complete program, run with clu-jvm and PCLU when the
  book is checked; the output shown is the recorded output of that run.
  Where only part of a program matters, the text shows an excerpt
  (`% begin excerpt` / `% end excerpt`), but the whole program is checked.
- Examples are longer and more numerous than strictly necessary: each new
  operation is shown in use, and each chapter has at least one example of
  realistic size (50 to 150 lines).
- Comparisons with other languages (Java, C#, Python, C++, Rust, Go,
  Haskell, ML) go into `comparison` boxes, where they help to understand
  CLU; they are not a survey.
- Mistakes that are easy to make go into `pitfall` boxes, if possible with
  a program that shows the wrong behavior or the error message.
- Where the implementations differ, or differ from the Reference Manual, an
  `implnote` says so; Appendix C collects these notes.
- History only with a source: Liskov, "A History of CLU" (HOPL II, 1993);
  Liskov, Snyder, Atkinson, Schaffert, "Abstraction Mechanisms in CLU"
  (CACM 20(8), 1977); the Reference Manual. The terms of the Reference
  Manual are given where they differ from today's terms.

## Chapters

Preface: who the book is for, the conventions, the two implementations,
the Reference Manual as the definition of the language.

1. **Introduction.** Where CLU comes from and what it influenced; a first
   program; running programs with `clu` and with PCLU; the editor support.
2. **Lexical structure and basic types.** Names (not case-sensitive),
   reserved words, comments; `int` (32 bits, overflow signals), `real`,
   `bool`, `char`, `string`, `null`; literals and escapes; operators as
   abbreviations for calls of operations (`a + b` is `int$add(a, b)`);
   precedence.
3. **Objects and variables.** Objects and variables, sharing; mutable and
   immutable types; `equal`, `similar`, `copy`; declarations with and
   without initialization, multiple assignment; uninitialized variables.
4. **Statements and control flow.** Blocks and scopes; `if`/`elseif`,
   `while`, `for` over iterators, `break`, `continue`, `return`; `cand` and
   `cor`; expressions as statements.
5. **Procedures.** Arguments and results, call by sharing, several results,
   recursion, procedures as values (`proctype`), `own` variables, equates,
   `start_up`.
6. **Exceptions.** `signals`, `signal`, `except when`, `others`,
   `resignal`, `exit`, `failure`; exceptions with results; unhandled
   exceptions; designing with exceptions.
7. **Iterators.** `iter` and `yield`; the built-in iterators; iterators with
   signals; nested loops over iterators; iterators as parameters.
8. **Strings, characters and sequences.** Every operation of `string`,
   `char` and `sequence`, with examples; taking text apart, searching,
   formatting.
9. **Arrays.** Bounds (`low`, `high`), growing at both ends; every
   operation; sorting and searching; shared arrays.
10. **Records, structs, oneofs and variants.** `record` and `struct`,
    `oneof` and `variant`, `tagcase`; constructors, the `x.f` notation.
11. **Data abstraction with clusters.** `cluster`, `rep`, `cvt`, `up` and
    `down`; invariants and abstraction functions; mutable and immutable
    abstractions; operators for new types (`add`, `equal`, `get_f`,
    `set_f`); `copy`, `similar`.
12. **Parameterized modules.** Type and value parameters, `where` clauses;
    parameterized procedures, iterators and clusters; operations required
    of a type parameter.
13. **any and force.** The type `any`, `force[T]`, when they are needed.
14. **Input and output.** `stream` (primary input and output, files),
    `file_name`, `istream`; formatting numbers (`int$unparse`, `real` with
    `f_form`, `e_form`, `g_form`); program arguments; time and date.
15. **Programs of several units.** Units, interface files (`.spc`),
    `--lib`, compiling units separately with `clu --compile` and with PCLU;
    writing a library.
16. **A larger program.** A case study of 400 to 600 lines: an interpreter
    for a small expression language with lexer, parser (oneof trees),
    evaluation, errors as signals, and a cluster for environments.

## Appendices

- **A. Syntax.** The tokens, the complete grammar in EBNF, and the
  directives `# include`, `# extend` and `# normal`.
- **B. The library.** Every type and every operation of the built-in types
  and of the bundled library, with heading, signals, description and
  examples. `BookConsistencyTest` checks that every operation is there.
- **C. Implementations.** clu-jvm (32 and 64 bits) and PCLU, the corrections
  made to PCLU, the remaining differences, departures from the Reference
  Manual, and rules for portable programs.
- **D. Tools.** `clu` with all options; PCLU (compiling, linking,
  libraries); the VS Code extension.
- **E. Glossary.** CLU terms and their names today.
- Bibliography and index.
