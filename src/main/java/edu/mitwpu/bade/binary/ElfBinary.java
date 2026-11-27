package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.ResolvedAddress;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** A parsed ELF file. All addresses are static (file virtual) addresses. */
public interface ElfBinary {
    Path path();
    ElfHeader header();                 // type, machine, entry, isPie, class, endianness
    List<Section> sections();
    List<Symbol> functions();           // sorted by address, deduplicated
    List<String> warnings();            // non-fatal problems found while parsing
    byte[] sectionBytes(Section s);     // empty array for SHT_NOBITS
    Optional<Section> sectionByName(String name);
    Optional<Section> sectionAt(long staticAddress);
    Optional<Symbol> symbolAt(long staticAddress);
    Optional<Symbol> symbolByName(String name);
    OptionalLong fileOffsetOf(long staticAddress);
    ResolvedAddress resolve(long staticAddress);   // never throws; unknown parts are "?"
}
