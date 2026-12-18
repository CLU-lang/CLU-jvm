# Debugger

CLU-jvm has a debugger for the Debug Adapter Protocol (DAP). The VS Code
extension starts it with F5 or *CLU: Debug File*. It is part of
`clu-jvm.jar` (`clu --dap`) and runs the program on the interpreter in debug
mode, in the same process.

This document describes what the debugger does, how it is built, and why.
Its code is in `org.clu.dap`. The hooks it needs are in `org.clu.interp`:
`Debugging`, `Activation`, `Debug` and `Probe`. Expressions are checked by
`org.clu.sema.Snippet`.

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
  - `initialize`, `launch`, `setBreakpoints`, `setFunctionBreakpoints`,
    `setExceptionBreakpoints`, `configurationDone`;
  - `threads` (one thread, `main`), `stackTrace`, `scopes`, `variables`,
    `source`, `exceptionInfo`;
  - `continue`, `next`, `stepIn`, `stepOut`, `pause`, `terminate`,
    `disconnect`;
  - `evaluate`, `setVariable` and `completions` (section 7), `cancel`;
  - breakpoints with a condition, a hit count or a log message.
- Not supported: everything else, among it `attach`, `restart`,
  `setExpression` and data breakpoints.

**Threads:**
- A reader thread reads the requests.
- The program runs on a thread with a 1 GiB stack, as on the command line.
- While the program is paused, it waits on a monitor. The requests that look
  at the paused program (`stackTrace`, `scopes`, `variables`, `evaluate`,
  `setVariable`, `completions`) go to the program thread, which answers them in order while
  it waits. Only that thread touches the activations and the objects of the
  program, and an evaluation runs the program's code there, as if the paused
  routine had invoked it.
- The reader answers all other requests itself, so `terminate` works also
  while an evaluation runs.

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

**Conditions, hit counts and log messages.** They are checked when the
breakpoint is set, in the scope of the first statement on its line
(section 7). A breakpoint whose expression has an error stays unverified, with
the message of the error.
- The **condition** must be of type `bool`. When the program arrives at the
  line, the condition is evaluated; if it is false, the program goes on. If it
  cannot be evaluated (it signals, or the user pauses while it runs), the
  program stops there and the Debug Console tells why.
- The **hit count** counts the arrivals with a true condition. It is a number
  after one of `==`, `>`, `>=`, `<`, `<=` and `%`. A bare number means `>=`:
  stop at that arrival and every later one. `%3` stops at every third arrival.
  Setting the breakpoints of a file again starts the counts from 0.
- A **log message** makes a logpoint: it writes the message to the Debug
  Console and goes on. Expressions in braces are replaced by their values; a
  string appears without quotes, other values as in the Variables view. Two
  braces in a row (`{{`, `}}`) stand for one brace.

**Once per arrival.** A breakpoint stops when the program arrives at its line:
- when the line differs from that of the statement before;
- or when the routine differs;
- or when the program goes back to an earlier statement (a loop).

So a line with two statements stops once, and a loop written on one line
stops on every pass.

**Function breakpoints** name a routine of the program instead of a line:
- `p` names a procedure or iterator, `c$op` an operation of a cluster;
- without actual parameters, the breakpoint stops in every instance; with
  them, as in `sort[int]` or `box[int]$get`, only in that instance. The
  instance is written as the call stack shows it; white space does not count;
- the breakpoint stops at the first statement that the routine reports when it
  is entered, not when an iterator resumes after a `yield`;
- a name that is no routine of the program, a cluster without an operation,
  actual parameters for a routine without parameters, and a routine without
  statements leave the breakpoint unverified, with a message. Routines of the
  library cannot be named: their statements report nothing;
- a condition and a hit count work as for a line, checked in the scope of the
  routine's first statement; the reason of the stop is `function breakpoint`.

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

## 7. Expressions

Watches, the Debug Console, hovers, the conditions and log messages of
breakpoints and `setVariable` take CLU expressions.

**Checked as code of the paused routine.** `Snippet` parses the expression
and checks it with the front end, as if it stood before the statement where
the routine is paused:
- it sees the arguments, the own variables and equates of the routine and of
  its cluster, the program's modules and top-level equates;
- of the local variables and block equates, only those visible at the
  statement (section 6);
- in a cluster operation, `up` and `down` and the representation work as in
  the operation's code;
- in a routine with parameters or an operation of a cluster with parameters,
  the expression is checked for the instance that is paused: the parameters
  stand for the instance's actual types and constants, so the expression may
  use every operation of the actual types, whatever the `where` clause
  requires. `x + 1` in `show[t]` works while `show[int]` is paused and is an
  error in `show[real]`.

The result of the check is an analysis of the expression that falls back on
the analysis of the unit for the names it refers to.

**Checking for an instance.** The checker replaces the parameters by the
actual ones wherever a type comes into the expression from the routine:
- type parameters and the types of variables;
- equates, the representation and `cvt`;
- the operations of the routine's own cluster, as in `get(make(9))`.

Equates are still resolved once for all instances, and the analysis of the
unit does not change.

**Breakpoints in generic routines.** The condition and the log message of a
breakpoint are checked when the breakpoint is set, before any instance
exists, so they are checked for all instances first. If an expression is
wrong for all instances but the routine or its cluster has parameters,
`Expression` keeps the breakpoint verified. It then checks the expression
again for each instance the program comes to:
- where the condition is wrong or not of type bool, the program stops, with
  a message in the Debug Console, as for a condition that fails;
- where an expression of a log message is wrong, the message shows the error
  in angle brackets, as in `<type bool has no operation add>`.

A syntax error makes the breakpoint unverified, as does an error in a routine
without parameters.

**Translated for the instance.** `Probe` translates the expression with the
interpreter's `Lowerer` for the routine instance of the frame, with the
instance's actual parameters. The translation reads the variables from the
slots of the instance's frame. A variable that the routine never uses has no
slot and cannot be evaluated. The probes of breakpoints are kept, one per
routine instance.

**Evaluated on the program thread.** Invocations in an expression run as
usual:
- their statements do not stop, not even at breakpoints, and a failure in them
  is the result of the evaluation, not a stop;
- their output goes where the program's output goes.

**An evaluation ends early** with an error:
- when it runs longer than 10 seconds; under the mouse, 1 second;
- when the client cancels the request;
- when it runs code of the program under the mouse;
- when the client asks to pause while a condition is evaluated;
- when the program is terminated.

The time is checked at the statements of the program's own code, so a loop in
the library is not interrupted, but every loop of the program is.

**Under the mouse** only names and the selection of components and elements
are evaluated (`p.x`, `a[i]`), and no code of the program runs: `p.x` of a
cluster written in the program fails, because `get_x` is the program's code.

**Changing variables** (`setVariable`):
- what can change: the variables of the *Locals* and *Own* scopes, the
  elements of arrays, and the components of records;
- what cannot: sequences and structs (immutable), oneofs, variants, and the
  representation of a cluster object;
- the new value is an expression, evaluated in the frame that the variable
  belongs to; it must have the type of the variable (any type for `any`).

**Completion in the Debug Console** (`completions`) uses the code of the
editor's completion (`lsp/Completion`), through `lsp/ExpressionCompletion`:
- the text up to the cursor is checked as an expression of the paused frame,
  with a marker at the cursor and the brackets still open closed after it;
- after `type$` come the operations of the type, after `value.` its fields
  (the operations `get_f`), in a record constructor the field names;
- elsewhere come the names visible at the statement, nearer ones first, and the
  reserved words of expressions;
- in a generic routine, types are those of the paused instance: `t$` in
  `same[int]` proposes the operations of `int`;
- inside a cluster, its operations that are not exported and the
  representation count, as in its code;
- in a string or character literal, and while the program runs, nothing is
  proposed. The client replaces the word before the cursor and filters the
  proposals by it.

## 8. Exceptions

Two exception filters are offered:

| Filter | Default | Stops |
|---|---|---|
| Failures | on | where a failure arises, even if a caller handles it later; the reason is `exception` with the failure text, and `exceptionInfo` gives it |
| Signal statements | off | at every `signal` statement of the program's own code, before the exception is raised |

## 9. Pause and terminate

- **Pause** stops at the next statement of the program's own code.
- **Terminate:**
  - a paused program ends at once;
  - a running one ends at its next statement;
  - if it is not there within 1.5 seconds (it waits for input, or runs for
    long in library code), the debugger ends its process.

At the end, the debugger sends `exited` with the exit status, and then
`terminated`.

## 10. Tests

- **`DebuggerTest` (23 cases):**
  - breakpoints: verified, moved and unverified;
  - every kind of step, in plain code and around iterators;
  - `while` loops and the stack with loop bodies;
  - scopes and every kind of value, also with `int` of 64 bits;
  - library frames, the failure and signal filters, a stack overflow;
  - pause, terminate, input from a file, the order of the output, a program
    with errors, `stopOnEntry`, `evaluate` under the mouse and `noDebug`.
- **`ExpressionTest` (15 cases):**
  - evaluation in the scope of a statement, in cluster operations, in callers,
    in two instances of a generic routine and in an operation of a generic
    cluster, with errors of every kind;
  - results with children, hovers without code, evaluations that call
    breakpoints, fail or print, and an endless one;
  - conditions, every form of hit count, logpoints, wrong breakpoints, a
    condition that fails, a condition and a log message in a generic routine
    that fit one instance and not another;
  - changed variables, elements and components.
- **`FunctionBreakpointTest` (2 cases):** every instance and one instance,
  the stop at the first statement, the names that stay unverified, a
  condition that fits one instance and not another, and a hit count.
- **`ConsoleCompletionTest` (2 cases):** names, operations and fields at a
  statement, after open brackets, in a literal, in an instance of a generic
  routine and inside a cluster; nothing while the program runs.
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

## 11. Not built

- data breakpoints;
- `setExpression`, `restart` and `attach`.
