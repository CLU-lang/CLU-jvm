package org.clu.testing;

import java.lang.reflect.RecordComponent;
import java.util.List;

import org.clu.source.Span;

/** Renders a syntax tree as text without source positions, to compare trees by structure. */
public final class AstShape {

    private AstShape() {
    }

    public static String of(Object node) {
        StringBuilder out = new StringBuilder();
        append(out, node);
        return out.toString();
    }

    private static void append(StringBuilder out, Object value) {
        if (value instanceof List<?> list) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(' ');
                }
                append(out, list.get(i));
            }
            out.append(']');
        } else if (value instanceof Record record) {
            out.append('(').append(record.getClass().getSimpleName());
            for (RecordComponent component : record.getClass().getRecordComponents()) {
                if (component.getType() == Span.class) {
                    continue;
                }
                out.append(' ');
                try {
                    append(out, component.getAccessor().invoke(record));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            out.append(')');
        } else if (value instanceof String s) {
            out.append('"').append(s.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        } else if (value instanceof Character c) {
            out.append("'#").append((int) c).append('\'');
        } else {
            out.append(value);
        }
    }
}
