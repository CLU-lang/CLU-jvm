package org.clu.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class FormatterTest {

    /** Formats with width 4 and checks that the result is a fixed point. */
    private static String format(String text) {
        Formatter.Result r = Formatter.format(text, 4);
        assertFalse(r.refused(), () -> r.refusal() + " " + r.diagnostics());
        Formatter.Result again = Formatter.format(r.text(), 4);
        assertFalse(again.changed(), () -> "not idempotent:\n" + r.text());
        return r.text();
    }

    @Test
    void bodiesAreOneLevelDeeperAndEndIsAlignedWithTheOpener() {
        String in = """
                p = proc (n: int) returns (int)
                      if n < 0 then
                   return(0)
                          elseif n = 0 then
                 return(1)
                  else
                        return(n)
                    end
                        end p
                """;
        assertEquals("""
                p = proc (n: int) returns (int)
                    if n < 0 then
                        return(0)
                    elseif n = 0 then
                        return(1)
                    else
                        return(n)
                    end
                end p
                """, format(in));
    }

    @Test
    void theDeeperEndOfTheManualLayoutMovesOut() {
        String in = """
                start_up = proc ()
                    for i: int in int$from_to(1, 3) do
                        while false do
                            end
                        begin
                            end
                        end
                    end start_up
                """;
        assertEquals("""
                start_up = proc ()
                    for i: int in int$from_to(1, 3) do
                        while false do
                        end
                        begin
                        end
                    end
                end start_up
                """, format(in));
    }

    @Test
    void clusterOperationsAreOneLevelDeeper() {
        String in = """
                counter = cluster is create, next
                rep = record[n: int]
                own made: int := 0
                create = proc () returns (cvt)
                made := made + 1
                return(rep${n: 0})
                end create
                next = proc (c: cvt) returns (int)
                c.n := c.n + 1
                return(c.n)
                end next
                end counter
                """;
        assertEquals("""
                counter = cluster is create, next
                    rep = record[n: int]
                    own made: int := 0
                    create = proc () returns (cvt)
                        made := made + 1
                        return(rep${n: 0})
                    end create
                    next = proc (c: cvt) returns (int)
                        c.n := c.n + 1
                        return(c.n)
                    end next
                end counter
                """, format(in));
    }

    @Test
    void tagArmsAreOneLevelDeeperThanTagcase() {
        String in = """
                show = iter (x: oneof[a: int, b: string]) yields (string)
                tagcase x
                tag a (n: int):
                yield(int$unparse(n))
                tag b (s: string): yield(s)
                others:
                end
                end show
                """;
        assertEquals("""
                show = iter (x: oneof[a: int, b: string]) yields (string)
                    tagcase x
                        tag a (n: int):
                            yield(int$unparse(n))
                        tag b (s: string): yield(s)
                        others:
                    end
                end show
                """, format(in));
    }

    @Test
    void exceptOnItsOwnLineStaysAtTheIndentOfTheStatement() {
        String in = """
                f = proc (s: string) returns (int)
                  n: int := int$parse(s)
                  except when bad_format: return(0)
                         when overflow: return(-1)
                  end
                    return(n)
                end f
                """;
        assertEquals("""
                f = proc (s: string) returns (int)
                    n: int := int$parse(s)
                    except when bad_format: return(0)
                           when overflow: return(-1)
                    end
                    return(n)
                end f
                """, format(in));
    }

    @Test
    void aDeeperExceptKeepsItsDistanceToTheStatement() {
        String in = """
                f = proc (s: string) returns (int)
                    n: int := int$parse(s)
                            except when bad_format: return(0)
                                   when overflow: return(-1)
                            end
                    return(n)
                end f
                """;
        assertEquals("""
                f = proc (s: string) returns (int)
                    n: int := int$parse(s)
                            except when bad_format: return(0)
                                   when overflow: return(-1)
                            end
                    return(n)
                end f
                """, format(in));
    }

    @Test
    void handlersAfterAnExceptThatEndsItsLineAreOneLevelDeeper() {
        String in = """
                g = proc ()
                    begin
                        x: int := 1
                    end except
                    when bounds: x: int := 2
                    others:
                    y: int := 3
                    end
                end g
                """;
        assertEquals("""
                g = proc ()
                    begin
                        x: int := 1
                    end except
                        when bounds: x: int := 2
                        others:
                            y: int := 3
                    end
                end g
                """, format(in));
    }

    @Test
    void anOpenerInTheMiddleOfALineCounts() {
        String in = """
                h = proc ()
                    n: int := int$parse("1") except when bad_format:
                              n := 0
                              end
                end h
                """;
        assertEquals("""
                h = proc ()
                    n: int := int$parse("1") except when bad_format:
                        n := 0
                    end
                end h
                """, format(in));
    }

    @Test
    void statementsAfterAFirstOneOnTheOpenersLineAreAlignedWithIt() {
        String in = """
                t = proc (po: stream, s: string)
                    n: int := int$parse(s)
                        except when bad_format: stream$putl(po, "no")
                                       return
                               when overflow:   stream$putl(po, "big")
                                 return
                        end
                end t
                """;
        assertEquals("""
                t = proc (po: stream, s: string)
                    n: int := int$parse(s)
                        except when bad_format: stream$putl(po, "no")
                                                return
                               when overflow:   stream$putl(po, "big")
                                                return
                        end
                end t
                """, format(in));
    }

    @Test
    void bodiesOfAlignedHandlersAreOneLevelRightOfTheirWhen() {
        String in = """
                d = proc (s: string)
                    n: int := int$parse(s)
                        except when bad_format:
                            n := 0
                                   when overflow:
                         n := 1
                        end
                end d
                """;
        assertEquals("""
                d = proc (s: string)
                    n: int := int$parse(s)
                        except when bad_format:
                                   n := 0
                               when overflow:
                                   n := 1
                        end
                end d
                """, format(in));
    }

    @Test
    void theLayoutOfTheReferenceManualIsKept() {
        String in = """
                gen = iter () yields (int)
                      yield (1)
                          except when bounds:
                                     yield (2)
                                 end
                      for i: int in gen() do
                      end except when bounds:
                                     yield (3)
                                 end
                end gen
                """;
        assertEquals("""
                gen = iter () yields (int)
                    yield (1)
                        except when bounds:
                                   yield (2)
                               end
                    for i: int in gen() do
                    end except when bounds:
                                   yield (3)
                               end
                end gen
                """, format(in));
    }

    @Test
    void resignalOnItsOwnLineKeepsItsLevel() {
        String in = """
                k = proc (s: string) returns (int) signals (bad_format)
                    n: int := int$parse(s)
                             resignal bad_format
                  return(int$parse(s))
                  resignal bad_format
                end k
                """;
        assertEquals("""
                k = proc (s: string) returns (int) signals (bad_format)
                    n: int := int$parse(s)
                             resignal bad_format
                    return(int$parse(s))
                    resignal bad_format
                end k
                """, format(in));
    }

    @Test
    void continuationLinesKeepTheirDistanceToTheStatement() {
        String in = """
                  p = proc [T: type] (a: array[T])
                            where T has lt: proctype (T, T) returns (bool)
                      stream$putl(stream$primary_output(), "a" ||
                                                           "b")
                      if true
                      cand false then
                      end
                      q: array[int] := array[int]$[1,
                  2]
                  end p
                """;
        assertEquals("""
                p = proc [T: type] (a: array[T])
                          where T has lt: proctype (T, T) returns (bool)
                    stream$putl(stream$primary_output(), "a" ||
                                                         "b")
                    if true
                    cand false then
                    end
                    q: array[int] := array[int]$[1,
                        2]
                end p
                """, format(in));
    }

    @Test
    void elseIsAlignedWithThenAtTheStartOfALine() {
        String in = """
                m = proc (a: int) returns (int)
                    if a < 0
                        then return(0)
                        else return(a)
                    end
                end m
                """;
        assertEquals(in, format(in));
    }

    @Test
    void commentLinesTakeTheIndentOfTheNextLineOfCode() {
        String in = """
                % header
                a = proc ()
                x: int := 1    % trailing  \s
                     % before end
                end a
                   % between
                b = proc ()
                end b
                  % last
                """;
        assertEquals("""
                % header
                a = proc ()
                    x: int := 1    % trailing
                    % before end
                end a
                % between
                b = proc ()
                end b
                % last
                """, format(in));
    }

    @Test
    void aCommentLineInTheFirstColumnStaysThere() {
        String in = """
                a = proc ()
                  x: int := 1
                % x := 2
                  end a
                """;
        assertEquals("""
                a = proc ()
                    x: int := 1
                % x := 2
                end a
                """, format(in));
    }

    @Test
    void tabsTrailingWhiteSpaceAndLineEnds() {
        assertEquals("p = proc ()\r\n    x: int := 1\r\n\r\nend p\r\n",
                format("p = proc ()\r\n\tx: int := 1  \r\n  \r\nend p\r\n\r\n\r\n"));
        assertEquals("p = proc ()\nend p\n", format("p = proc ()\nend p"));
        assertEquals("", format("\n\n"));
    }

    @Test
    void aLineWithAFormFeedIsLeftAlone() {
        String in = "a = proc ()\nend a\n\f\nb = proc ()\nend b\n";
        assertEquals(in, format(in));
    }

    @Test
    void theWidthCanBeChosen() {
        Formatter.Result r = Formatter.format("p = proc ()\nif true then\nend\nend p\n", 2);
        assertEquals("p = proc ()\n  if true then\n  end\nend p\n", r.text());
    }

    @Test
    void textThatIsFormattedHasNoEdits() {
        Formatter.Result r = Formatter.format("p = proc ()\n    x: int := 1\nend p\n", 4);
        assertFalse(r.changed());
        assertEquals("p = proc ()\n    x: int := 1\nend p\n", r.text());
    }

    @Test
    void editsReplaceOnlyChangedLines() {
        String in = "a = proc ()\nx: int := 1\nend a\n";
        Formatter.Result r = Formatter.format(in, 4);
        assertEquals(List.of(new Formatter.Edit(12, 23, "    x: int := 1")), r.edits());
        assertEquals(r.text(), Formatter.apply(in, r.edits()));
    }

    @Test
    void aTextWithSyntaxErrorsIsNotFormatted() {
        Formatter.Result r = Formatter.format("p = proc ()\n  x := \nend p\n", 4);
        assertTrue(r.refused());
        assertEquals(Formatter.SYNTAX_ERRORS, r.refusal());
        assertNull(r.text());
        assertTrue(r.edits().isEmpty());
        assertFalse(r.diagnostics().isEmpty());
    }

    @Test
    void literalsOf64BitProgramsAreNoError() {
        assertEquals("big = 1000000000000\n", format("big = 1000000000000\n"));
    }
}
