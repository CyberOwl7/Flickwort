// SPDX-License-Identifier: GPL-3.0-only

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import morfologik.stemming.Dictionary;
import morfologik.stemming.DictionaryLookup;
import morfologik.stemming.WordData;

/** Writes a dictionary of morfologik as text: each word, its stem and its tags. See build_grammar.py. */
public class DumpForms {
    public static void main(String[] args) throws Exception {
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(args[1]), StandardCharsets.UTF_8))) {
            for (WordData word : new DictionaryLookup(Dictionary.read(Path.of(args[0])))) {
                out.println(word.getWord() + "\t" + word.getStem() + "\t" + word.getTag());
            }
        }
    }
}
