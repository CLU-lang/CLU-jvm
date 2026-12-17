# Debugger

CLU-jvm has a debugger for the Debug Adapter Protocol (DAP). The VS Code
extension starts it with F5 or *CLU: Debug File*. It is part of
`clu-jvm.jar` (`clu --dap`) and runs the program on the interpreter in debug
mode, in the same process.

This document describes what the debugger does, how it is built, and why.
Its code is in `org.clu.dap`. The hooks it needs are in `org.clu.interp`:
`Debugging`, `Activation` and `Debug`.

## 1. Why the interpreter

The first plan was a debugger on the bytecode back end: a DAP adapter that
controls a second JVM over JDI, with an attribute in every class file that
describes what the standard tables cannot (`docs/bytecode-backend.md`
section 11). The interpreter was chosen instead:

- **Same behavior.** The interpreter runs every golden case and every
  conformance test with the same output as the bytecode back end. Both share
  the front end and the run-time library.
- **No mapping back to CLU.** On the JVM, one CLU routine can be:
  - several methods (parts of a cut method, an iterator copied for each `for`
    statement);
  - an object of a body class whose fields hold copies of the routine's
    variables.

  The debugger would have to put these together again into one CLU frame,
  and get stepping right across them. In the interpreter a loop body runs on
  the frame of its routine, and a variable has one slot.
- **No second process for debugging.** The interpreter pauses by not
  returning from a hook, and the debugger reads its frames directly. JDI
  would need a JDK with the module `jdk.jdi` and a debuggee process
  controlled over JDWP. It would also have to read values field by field
  through JDI.
- **Less work and less risk.** The interpreter needs no new attribute in the
  class files, no special debug mode of the code generator and no mapping of
  JVM frames. The JDI design was estimated at three to four weeks, with the
  step behavior as the main risk.

The cost is speed. The interpreter is about 7 to 10 times slower than the
bytecode back end on programs that run for seconds. Debug mode without
breakpoints adds up to a third more (section 3).

## 2. Processes and protocol

**Two ways to run**, chosen by the launch attribute `console`:

| `console` | The debugger | The program |
|---|---|---|
| `debugConsole` (default) | `java -jar clu-jvm.jar --dap`, with DAP on stdin and stdout | output goes to the Debug Console as `output` events; input comes from the file `stdin`, or is empty |
| `integratedTerminal` | in a VS Code terminal: `java -jar clu-jvm.jar --dap-connect=PORT:TOKEN` | uses the terminal for input and output |

**How the terminal mode connects:**
- The extension listens on a port of 127.0.0.1 and starts the terminal.
- The debugger connects and first sends the token, a random value.
- The extension then relays the DAP messages between VS Code and that
  connection (`vscode/dapRelay.js`).
- A connection with a wrong token, and any second connection, is closed.

**The launch attributes:**

| Attribute | Meaning |
|---|---|
| `program` | the file with `start_up` |
| `args` | the command line arguments of the program |
| `cwd` | the directory that relative file names refer to (default: that of the program) |
| `stopOnEntry` | stop at the first statement |
| `console` | see above |
| `stdin` | the input file in the Debug Console mode |
| `cluOptions` | `--int-bits=64` and `--lib PATH` |

Without `cluOptions`, the extension takes them from the settings `clu.intBits`
and `clu.libraries`, as Run File does. The debugger checks the program with
the code of the command line (`Main.prepare`). A program with errors gets its
messages as `stderr` output, and its `launch` fails. *Run Without Debugging*
(`noDebug`) runs the interpreter without hooks.

**Requests:**
- Supported:
  - `initialize`, `launch`, `setBreakpoints`, `setExceptionBreakpoints`,
    `configurationDone`;
  - `threads` (one thread, `main`), `stackTrace`, `scopes`, `variables`,
    `source`, `exceptionInfo`;
  - `continue`, `next`, `stepIn`, `stepOut`, `pause`, `terminate`,
    `disconnect`;
  - `evaluate`, for names of variables only, which is enough for hovers and
    watches.
- Not supported: everything else, among it `attach`, `restart`,
  `setVariable`, conditional breakpoints, logpoints and function breakpoints.

**Threads:**
- A reader thread answers the requests.
- The program runs on a thread with a 1 GiB stack, as on the command line.
- While the program is paused, it waits on a monitor, and the reader looks at
  its activations.

## 3. Debug mode of the interpreter

**Hooks:** an `Interpreter` constructed with a `Debugging` hook translates the
program's own routines with hooks.

- Every statement becomes a `Step` node that reports its start and then runs
  it.
- The test of a `while` statement and of every `elseif` arm reports itself on
  each evaluation, so stepping stops at the `while` line on every pass.
- These statements report nothing of their own, because the statements in
  them report: a declaration without a value, `begin`, `except` and
  `resignal`.
- The library written in CLU (`bigint`, `pstream`, `table`, the sort
  routines, ...) gets no hooks. The debugger never stops in it, but its
  activations are on the stack.

**Activations:**
- When debugging, `UserRoutine.run` pushes an `Activation` with the routine
  instance and its frame, and pops it when the routine ends.
- The body of a `for` statement over an iterator written in CLU gets an
  activation of its own for each item. It holds the frame of the routine
  that contains the statement.
- So the stack reads like the program:
  1. the body, at its statement;
  2. the iterator, at its `yield`;
  3. the routine, at its `for`.

**Failures:**
- Where an exception that a routine does not handle becomes a `failure`, or
  a failure leaves a routine, `UserRoutine` reports it.
- The report comes while the activation is still on the stack.
- Each failure is reported once, in the activation where it arises.
- A stack overflow is the exception: the debugger needs room on the stack to
  pause, so it is reported 64 activations further down, as the failure
  unwinds the stack.

**Measured cost.** Debug mode without breakpoints, against
`--backend=interp`, start included, interleaved, three rounds:

| Program | `--backend=interp` | debug mode |
|---|---|---|
| `Perfect_totient_numbers` | 3.7 s | 4.9 s |
| `Hailstone_sequence` | 0.92 s | 1.19 s |
| `Sequence_of_non-squares` | 0.60 s | 0.65 s |
| `De_Bruijn_sequences` | 0.47 s | 0.45 s |

On the golden cases, which mostly run for less than a second, the suites take
1.7 to 1.8 times as long as without hooks.

## 4. Breakpoints

**Where a breakpoint can stop.**
- `Lines` lists the lines of a unit where a statement reports, by the same
  rules as the interpreter.
- A breakpoint on a line without such a statement moves to the next line that
  has one.
- A breakpoint after the last statement, or in a file that is not a unit of
  the program, stays unverified.
- The units of `--lib` count as the program's own.

**Once per arrival.** A breakpoint stops when the program arrives at its line:
- when the line differs from that of the statement before;
- or when the routine differs;
- or when the program goes back to an earlier statement (a loop).

So a line with two statements stops once, and a loop written on one line
stops on every pass.

## 5. Stepping

Steps are decided by frame, not by the depth of the stack, so that iterators
behave as the program reads.

- **The frame of a step.** A step starts in a frame. For a loop body, that is
  the frame of the routine that contains the `for` statement.
- **Step Over** stops at the next statement in that frame, or at the first
  statement after the routine has returned or yielded to its caller's loop
  body.
  - The statements of an iterator run in its own frame, so stepping over the
    end of a loop body goes to the next pass of the body, never into the
    iterator.
  - Stepping over a `yield` goes into the loop body.
- **Step Out** stops at the first statement after the routine has returned,
  or yielded to its caller's loop body. Out of an iterator, the step lands in
  the loop body.
- **Step Into** stops at the next statement anywhere. Library code has no
  statements, so a call into the library ends up where the library calls
  back into the program, or after the call.

## 6. Stack, scopes and values

**The stack.**
- Each activation is a frame, named after its routine instance (`point$add`,
  `sort[int]`).
- A frame of the library has a source with a `sourceReference`; the `source`
  request gives its text.

**Scopes.**
- **Locals:** the arguments, and the variables visible at the statement:
  - those declared before it in an enclosing block;
  - and those of the `for` statement, handler or `tagcase` arm that encloses
    it.
- **Own:** the own variables of the routine and its cluster, if there are any.

**Values.** `Values` shows a value in the form of CLU, chosen by its type with
the actual type parameters of the instance:

| Type | Shown as | Children |
|---|---|---|
| `int`, `bool`, `char`, `real` | `42`, `true`, `'q'`, `1.500000e+00` | – |
| `string` | `"hi\n"`, cut after about 200 characters | – |
| `null` | `nil` | – |
| `array[t]`, `sequence[t]` | `[1, 2, 3]`; the low bound first if it is not 1 | `[low]` to `[high]`, paged |
| `record`, `struct` | `{x: 1, y: 2}` | the fields |
| `oneof`, `variant` | `some: 5` | the value |
| a cluster written in CLU | `point {x: 1, y: 2}` | `rep` |
| a routine | its name | – |
| `any` | the value, type `any (int)` | as the value |
| other built-in types | `<stream>` | – |
| a variable never assigned | `<unassigned>` | – |

**Limits of the values.**
- The short text goes two levels deep and stops after about 120 characters.
- Children are made only when the client asks for them, so cyclic structures
  are no problem.
- References are valid until the program goes on.

## 7. Exceptions

Two exception filters are offered:

| Filter | Default | Stops |
|---|---|---|
| Failures | on | where a failure arises, even if a caller handles it later; the reason is `exception` with the failure text, and `exceptionInfo` gives it |
| Signal statements | off | at every `signal` statement of the program's own code, before the exception is raised |

## 8. Pause and terminate

- **Pause** stops at the next statement of the program's own code.
- **Terminate:**
  - a paused program ends at once;
  - a running one ends at its next statement;
  - if it is not there within 1.5 seconds (it waits for input, or runs for
    long in library code), the debugger ends its process.

At the end, the debugger sends `exited` with the exit status, and then
`terminated`.

## 9. Tests

- **`DebuggerTest` (23 cases):**
  - breakpoints: verified, moved and unverified;
  - every kind of step, in plain code and around iterators;
  - `while` loops and the stack with loop bodies;
  - scopes and every kind of value, also with `int` of 64 bits;
  - library frames, the failure and signal filters, a stack overflow;
  - pause, terminate, input from a file, the order of the output, a program
    with errors, `stopOnEntry`, `evaluate` and `noDebug`.
- **`GoldenTest` in debug mode:** the golden cases of 32 and 64 bits and the
  programs of several units run in debug mode with a hook that checks the
  stack at statements but never pauses. They must give exactly the golden
  output.
- **`StepCorpusTest`:** steps through 30 golden programs with Step Into, at
  most 250 steps each. At every stop it reads the stack, the scopes and one
  level of every variable's children. Then the program runs to its end and
  must give the golden output.
- **`vscode/test/unit/dapRelay.test.js`:** the framing of the relay.
- **By hand in VS Code:** the checklist in `docs/language-server.md`
  section 6.

## 10. Not built yet

Stage 2:
- conditional breakpoints and logpoints;
- evaluating CLU expressions in watches and the Debug Console;
- changing variables (`setVariable`).

Expressions would be checked by the front end in the scope of the paused
routine, and translated by the interpreter's `Lowerer`.
