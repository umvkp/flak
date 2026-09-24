package dev.flak.ai.ui;

import io.noties.prism4j.Prism4j;
import io.noties.prism4j.annotations.PrismBundle;

@PrismBundle(include={"kotlin","java","javascript","json","python","sql","markup","css","c","cpp","swift","yaml"},grammarLocatorClassName=".GeneratedGrammarLocator")
public final class MarkdownGrammar {
    private MarkdownGrammar() {}
    public static Prism4j create() { return new Prism4j(new GeneratedGrammarLocator()); }
}
