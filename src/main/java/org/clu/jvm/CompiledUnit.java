package org.clu.jvm;

import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.clu.source.SourceText;

/**
 * A unit compiled ahead of time, as a {@link CompiledSet} holds it. Its {@code unit.properties}
 * say:
 *
 * <pre>
 * format=1
 * abi=...                 the conventions of the generated code and the library it was made for
 * int-bits=32             the width of int
 * interface-hash=sha256:  the hash of its interface, with the representations of its clusters
 * program=false           whether it is the program, the unit that defines start_up
 * source=FILE             the name of its source file
 * include.count=N         the files it includes, by the names of their include directives
 * include.1=NAME
 * depends.UNIT=sha256:    the interface of each other unit it was compiled with
 * </pre>
 */
public final class CompiledUnit {

    /** The version of the layout of a compiled unit. */
    static final String FORMAT = "1";

    private final CompiledSet set;
    private final String name;
    private final Properties properties;
    private final String interfacePath;
    private final String sourcePath;
    private final Map<String, String> includes;

    CompiledUnit(CompiledSet set, String name, Properties properties, String interfacePath, String sourcePath,
            Map<String, String> includes) {
        this.set = set;
        this.name = name;
        this.properties = properties;
        this.interfacePath = interfacePath;
        this.sourcePath = sourcePath;
        this.includes = includes;
    }

    public CompiledSet set() {
        return set;
    }

    /** The name of the unit: the name of its source file without {@code .clu}. */
    public String name() {
        return name;
    }

    public String format() {
        return properties.getProperty("format", "");
    }

    public String abi() {
        return properties.getProperty("abi", "");
    }

    public int intBits() {
        return Integer.parseInt(properties.getProperty("int-bits", "0"));
    }

    public String interfaceHash() {
        return properties.getProperty("interface-hash", "");
    }

    public boolean isProgram() {
        return Boolean.parseBoolean(properties.getProperty("program", "false"));
    }

    /** The hashes of the interfaces of the other units it was compiled with, by unit name. */
    public Map<String, String> depends() {
        Map<String, String> map = new TreeMap<>();
        for (String key : properties.stringPropertyNames()) {
            if (key.startsWith("depends.")) {
                map.put(key.substring("depends.".length()), properties.getProperty(key));
            }
        }
        return map;
    }

    /** The interface of the unit, with the representations of its clusters. */
    public SourceText interfaceText() {
        return set.source(interfacePath);
    }

    /** The source of the unit. */
    public SourceText source() {
        return set.source(sourcePath);
    }

    /** The text of a file the source includes, by the name in its include directive, or {@code null}. */
    SourceText include(String directive) {
        String path = includes.get(directive);
        return path == null ? null : set.source(path);
    }

    @Override
    public String toString() {
        return name + " in " + set;
    }
}
