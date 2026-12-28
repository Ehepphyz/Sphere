package com.sphere.core.commands.components.sedit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What :sedit knows of LaTeX: the symbols and how each is drawn and spaced, the commands with their arguments and the
 * package each needs, the environments, the packages, the document classes and what they load. Completion, the
 * palettes, the checks and the formula preview all read it here, so a word added here is known everywhere.
 */
final class TexWords {

    private TexWords() {
    }

    /** How a symbol is spaced in a formula: TeX's classes of atoms. */
    enum Kind { ORD, OP, BIN, REL, OPEN, CLOSE, PUNCT, INNER }

    /** A symbol: its command, the character that draws it, its class, its palette and the package it needs (or ""). */
    record Symbol(String name, int code, Kind kind, String group, String pkg) {
        String text() {
            return Character.toString(code);
        }
    }

    /** A command: its arguments as a snippet (each "#" a place to fill), the package it needs (or ""), what it does. */
    record Command(String name, String args, String pkg, String what) {
    }

    /** An environment: what follows its begin, its body ("#" a place to fill), the package it needs, what it is. */
    record Environment(String name, String args, String body, String pkg, String what) {
    }

    record Package(String name, String what) {
    }

    private static final Map<String, Symbol> SYMBOLS = new LinkedHashMap<>();
    private static final Map<String, Command> COMMANDS = new LinkedHashMap<>();
    private static final Map<String, Environment> ENVIRONMENTS = new LinkedHashMap<>();
    private static final Map<String, Package> PACKAGES = new LinkedHashMap<>();
    /** What a package or a class loads with it. */
    private static final Map<String, List<String>> LOADS = new HashMap<>();
    /** Words of units, for the check of units set in italics and of numbers stuck to their unit. */
    static final Set<String> UNITS = Set.of("eV", "keV", "MeV", "GeV", "TeV", "PeV", "fb", "pb", "nb", "mb", "ab", "mm", "cm",
        "km", "nm", "um", "fm", "ns", "ps", "ms", "fs", "kHz", "MHz", "GHz", "Hz", "mrad", "rad", "kV", "MV", "mA", "nA",
        "kg", "mg", "Gy", "Sv", "MW", "kW", "barn");
    /** Names of functions that LaTeX sets upright with a backslash. */
    static final Set<String> FUNCTIONS = Set.of("sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan", "sinh",
        "cosh", "tanh", "exp", "log", "ln", "lim", "max", "min", "sup", "inf", "det", "dim", "ker", "arg", "deg", "gcd", "Pr");

    static Map<String, Symbol> symbols() {
        return SYMBOLS;
    }

    static Map<String, Command> commands() {
        return COMMANDS;
    }

    static Map<String, Environment> environments() {
        return ENVIRONMENTS;
    }

    static Map<String, Package> packages() {
        return PACKAGES;
    }

    /** The packages any of which gives a command or a symbol ("" for none needed), or null when the word is not known. */
    static String packageOf(String command) {
        final Command c = COMMANDS.get(command);
        if (c != null) {
            return c.pkg();
        }
        final Symbol s = SYMBOLS.get(command);
        return s == null ? null : s.pkg();
    }

    static boolean known(String command) {
        return COMMANDS.containsKey(command) || SYMBOLS.containsKey(command) || PLAIN.contains(command);
    }

    /** Everything loaded with a package or class, itself included. */
    static Set<String> closure(Set<String> loaded) {
        final Set<String> out = new HashSet<>(loaded);
        final List<String> todo = new ArrayList<>(loaded);
        while (!todo.isEmpty()) {
            for (String p : LOADS.getOrDefault(todo.remove(todo.size() - 1), List.of())) {
                if (out.add(p)) {
                    todo.add(p);
                }
            }
        }
        return out;
    }

    /** True for a class whose packages are known here: only then is a missing package said to be missing. */
    static boolean knownClass(String name) {
        return LOADS.containsKey("class:" + name);
    }

    /** Symbols by palette, in the order of the palettes. */
    static Map<String, List<Symbol>> palettes() {
        final Map<String, List<Symbol>> out = new LinkedHashMap<>();
        for (Symbol s : SYMBOLS.values()) {
            if (!s.group().isEmpty()) {
                out.computeIfAbsent(s.group(), k -> new ArrayList<>()).add(s);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    // ------------------------------------------------------------------
    // Symbols: "name character class[ package]", one palette after the other
    // ------------------------------------------------------------------

    private static final String[][] SYMBOL_TABLE = {
        {"Greek", """
            alpha α o
            beta β o
            gamma γ o
            delta δ o
            epsilon ϵ o
            varepsilon ε o
            zeta ζ o
            eta η o
            theta θ o
            vartheta ϑ o
            iota ι o
            kappa κ o
            lambda λ o
            mu μ o
            nu ν o
            xi ξ o
            pi π o
            varpi ϖ o
            rho ρ o
            varrho ϱ o
            sigma σ o
            varsigma ς o
            tau τ o
            upsilon υ o
            phi ϕ o
            varphi φ o
            chi χ o
            psi ψ o
            omega ω o
            Gamma Γ o
            Delta Δ o
            Theta Θ o
            Lambda Λ o
            Xi Ξ o
            Pi Π o
            Sigma Σ o
            Upsilon Υ o
            Phi Φ o
            Psi Ψ o
            Omega Ω o
            """},
        {"Operators", """
            pm ± b
            mp ∓ b
            times × b
            div ÷ b
            cdot ⋅ b
            ast ∗ b
            star ⋆ b
            circ ∘ b
            bullet • b
            oplus ⊕ b
            ominus ⊖ b
            otimes ⊗ b
            oslash ⊘ b
            odot ⊙ b
            cap ∩ b
            cup ∪ b
            sqcap ⊓ b
            sqcup ⊔ b
            wedge ∧ b
            vee ∨ b
            setminus ∖ b
            amalg ⨿ b
            dagger † b
            ddagger ‡ b
            wr ≀ b
            diamond ⋄ b
            uplus ⊎ b
            ltimes ⋉ b amssymb
            rtimes ⋊ b amssymb
            boxtimes ⊠ b amssymb
            """},
        {"Big operators", """
            sum ∑ p
            prod ∏ p
            coprod ∐ p
            int ∫ p
            iint ∬ p amsmath
            iiint ∭ p amsmath
            oint ∮ p
            bigcap ⋂ p
            bigcup ⋃ p
            bigoplus ⨁ p
            bigotimes ⨂ p
            bigodot ⨀ p
            bigwedge ⋀ p
            bigvee ⋁ p
            biguplus ⨄ p
            bigsqcup ⨆ p
            """},
        {"Relations", """
            leq ≤ r
            geq ≥ r
            neq ≠ r
            approx ≈ r
            sim ∼ r
            simeq ≃ r
            cong ≅ r
            equiv ≡ r
            propto ∝ r
            ll ≪ r
            gg ≫ r
            lesssim ≲ r amssymb
            gtrsim ≳ r amssymb
            leqslant ⩽ r amssymb
            geqslant ⩾ r amssymb
            lessgtr ≶ r amssymb
            prec ≺ r
            succ ≻ r
            preceq ⪯ r
            succeq ⪰ r
            in ∈ r
            ni ∋ r
            notin ∉ r
            subset ⊂ r
            supset ⊃ r
            subseteq ⊆ r
            supseteq ⊇ r
            perp ⊥ r
            parallel ∥ r
            mid ∣ r
            nmid ∤ r amssymb
            vdash ⊢ r
            models ⊨ r
            asymp ≍ r
            doteq ≐ r
            triangleq ≜ r amssymb
            coloneqq ≔ r mathtools
            smile ⌣ r
            frown ⌢ r
            """},
        {"Arrows", """
            to → r
            gets ← r
            leftrightarrow ↔ r
            Rightarrow ⇒ r
            Leftarrow ⇐ r
            Leftrightarrow ⇔ r
            longrightarrow ⟶ r
            longleftarrow ⟵ r
            Longrightarrow ⟹ r
            Longleftarrow ⟸ r
            iff ⟺ r
            implies ⟹ r amsmath
            mapsto ↦ r
            longmapsto ⟼ r
            uparrow ↑ r
            downarrow ↓ r
            updownarrow ↕ r
            Uparrow ⇑ r
            Downarrow ⇓ r
            nearrow ↗ r
            searrow ↘ r
            swarrow ↙ r
            nwarrow ↖ r
            hookrightarrow ↪ r
            hookleftarrow ↩ r
            rightharpoonup ⇀ r
            leftharpoonup ↼ r
            rightleftharpoons ⇌ r
            leadsto ⇝ r amssymb
            """},
        {"Letters and signs", """
            partial ∂ o
            nabla ∇ o
            infty ∞ o
            hbar ℏ o
            ell ℓ o
            Re ℜ o
            Im ℑ o
            wp ℘ o
            aleph ℵ o
            emptyset ∅ o
            forall ∀ o
            exists ∃ o
            nexists ∄ o amssymb
            neg ¬ o
            top ⊤ o
            bot ⊥ o
            angle ∠ o
            triangle △ o
            square □ o amssymb
            blacksquare ■ o amssymb
            prime ′ o
            backslash \\ o
            surd √ o
            clubsuit ♣ o
            diamondsuit ♢ o
            heartsuit ♡ o
            spadesuit ♠ o
            checkmark ✓ o amssymb
            therefore ∴ r amssymb
            because ∵ r amssymb
            imath ı o
            jmath ȷ o
            S § o
            P ¶ o
            copyright © o
            pounds £ o
            """},
        {"Dots", """
            ldots … i
            cdots ⋯ i
            vdots ⋮ o
            ddots ⋱ i
            """},
        {"Delimiters", """
            langle ⟨ (
            rangle ⟩ )
            lfloor ⌊ (
            rfloor ⌋ )
            lceil ⌈ (
            rceil ⌉ )
            lvert | ( amsmath
            rvert | ) amsmath
            lVert ‖ ( amsmath
            rVert ‖ ) amsmath
            vert | o
            Vert ‖ o
            """},
        {"", """
            rightarrow → r
            leftarrow ← r
            le ≤ r
            ge ≥ r
            ne ≠ r
            land ∧ b
            lor ∨ b
            lnot ¬ o
            owns ∋ r
            dots … i
            dotsc … i amsmath
            dotsb ⋯ i amsmath
            varnothing ∅ o amssymb
            Box □ o amssymb
            lbrace { (
            rbrace } )
            lbrack [ (
            rbrack ] )
            lgroup ( (
            rgroup ) )
            hslash ℏ o amssymb
            colon : ,
            """},
    };

    // ------------------------------------------------------------------
    // Commands: "name | arguments | package | what it does"
    // ------------------------------------------------------------------

    private static final String COMMAND_TABLE = """
        documentclass|[#]{#}||The kind of document: article, report, book, letter, beamer...
        usepackage|{#}||Loads a package
        begin|{#}||Opens an environment
        end|{#}||Closes an environment
        input|{#}||Puts another .tex file here
        include|{#}||Puts another .tex file here, on pages of its own
        includeonly|{#}||Typesets only these included files
        title|{#}||The title, set by \\maketitle
        author|{#}||The authors, set by \\maketitle
        date|{#}||The date, set by \\maketitle (\\today for today's)
        maketitle|||Sets the title, the authors and the date
        tableofcontents|||The table of contents
        listoffigures|||The list of figures
        listoftables|||The list of tables
        part|{#}||A part
        chapter|{#}||A chapter (report, book)
        section|{#}||A section
        subsection|{#}||A subsection
        subsubsection|{#}||A subsubsection
        paragraph|{#}||A paragraph with a title
        subparagraph|{#}||A subparagraph with a title
        appendix|||What follows is appendices, numbered A, B...
        label|{#}||Names this place, for \\ref
        ref|{#}||The number of a labelled place
        pageref|{#}||The page of a labelled place
        eqref|{#}|amsmath|The number of an equation, in parentheses
        autoref|{#}|hyperref|The number of a labelled place with its kind: Figure 3
        nameref|{#}|hyperref|The title of a labelled section
        cref|{#}|cleveref|Numbers with their kind, several at once: figs. 1 to 3
        Cref|{#}|cleveref|\\cref at the start of a sentence
        cite|{#}||A citation
        citep|{#}|natbib|A citation in parentheses
        citet|{#}|natbib|A citation in the text: Author (year)
        textcite|{#}|biblatex|A citation in the text
        parencite|{#}|biblatex|A citation in parentheses
        autocite|{#}|biblatex|A citation in the style's own way
        bibliography|{#}||The references, from .bib files
        bibliographystyle|{#}||The style of the references: unsrt, plain, JHEP...
        addbibresource|{#}|biblatex|A .bib file, with its extension
        printbibliography||biblatex|The references
        bibitem|{#}||An entry of thebibliography
        footnote|{#}||A footnote
        textbf|{#}||Bold
        textit|{#}||Italics
        emph|{#}||Emphasis
        texttt|{#}||Typewriter
        textsc|{#}||Small capitals
        textsf|{#}||Sans serif
        textrm|{#}||Roman
        textsl|{#}||Slanted
        textup|{#}||Upright
        textmd|{#}||Medium weight
        textnormal|{#}||The document's own font
        underline|{#}||Underlined
        textsuperscript|{#}||Raised text
        textsubscript|{#}||Lowered text
        tiny|||Very small text from here
        scriptsize|||Text the size of exponents from here
        footnotesize|||Text the size of footnotes from here
        small|||Small text from here
        normalsize|||Text of the usual size from here
        large|||Larger text from here
        Large|||Larger still
        LARGE|||Larger still
        huge|||Huge text from here
        Huge|||The largest text
        bfseries|||Bold from here
        itshape|||Italics from here
        ttfamily|||Typewriter from here
        rmfamily|||Roman from here
        sffamily|||Sans serif from here
        scshape|||Small capitals from here
        centering|||Centers what follows
        raggedright|||Text not justified on the right
        raggedleft|||Text not justified on the left
        item|||An entry of a list
        caption|{#}||The caption of a figure or table
        includegraphics|[width=#\\textwidth]{#}|graphicx|A picture
        graphicspath|{{#/}}|graphicx|Where the pictures are
        rotatebox|{#}{#}|graphicx|Rotated text
        scalebox|{#}{#}|graphicx|Scaled text
        resizebox|{#}{#}{#}|graphicx|Text made to a size
        hline|||A line across the table
        cline|{#}||A line across some columns
        toprule||booktabs|The line above the table
        midrule||booktabs|The line under the headings
        bottomrule||booktabs|The line below the table
        cmidrule|{#}|booktabs|A line under some columns
        addlinespace||booktabs|A little space between rows
        multicolumn|{#}{#}{#}||A cell across columns
        multirow|{#}{*}{#}|multirow|A cell across rows
        newcommand|{\\#}{#}||A command of your own
        renewcommand|{\\#}{#}||Changes a command
        providecommand|{\\#}{#}||A command of your own, unless it exists
        newenvironment|{#}{#}{#}||An environment of your own
        newtheorem|{#}{#}||A kind of theorem
        DeclareMathOperator|{\\#}{#}|amsmath|A function name of your own
        DeclarePairedDelimiter|{\\#}{#}{#}|mathtools|A pair of delimiters of your own
        setlength|{\\#}{#}||Sets a length
        addtolength|{\\#}{#}||Adds to a length
        setcounter|{#}{#}||Sets a counter
        addtocounter|{#}{#}||Adds to a counter
        stepcounter|{#}||Adds one to a counter
        value|{#}||A counter's value
        arabic|{#}||A counter in figures
        roman|{#}||A counter in Roman figures
        Alph|{#}||A counter in capital letters
        numberwithin|{#}{#}|amsmath|Numbers one counter within another
        hspace|{#}||Horizontal space
        vspace|{#}||Vertical space
        hfill|||Space as wide as it can be
        vfill|||Space as high as it can be
        noindent|||This paragraph without its indent
        indent|||An indent
        par|||Ends the paragraph
        newline|||A new line
        linebreak|||A line break
        pagebreak|||A page break
        newpage|||A new page
        clearpage|||A new page, floats set first
        cleardoublepage|||A new right-hand page, floats set first
        smallskip|||A little vertical space
        medskip|||Some vertical space
        bigskip|||More vertical space
        textwidth|||The width of the text
        linewidth|||The width of the line
        columnwidth|||The width of the column
        textheight|||The height of the text
        baselineskip|||The distance between lines
        today|||Today's date
        LaTeX|||The LaTeX logo
        TeX|||The TeX logo
        verb|||Text as typed: \\verb+x+
        url|{#}|hyperref,url|An address
        href|{#}{#}|hyperref|A link with its text
        hypersetup|{#}|hyperref|Settings of the links
        texorpdfstring|{#}{#}|hyperref|What the PDF's outline says in place of a formula
        textcolor|{#}{#}|xcolor,color|Colored text
        color|{#}|xcolor,color|A color from here
        definecolor|{#}{#}{#}|xcolor,color|A color of your own
        colorbox|{#}{#}|xcolor,color|Text on a color
        captionsetup|{#}|caption|Settings of the captions
        captionof|{#}{#}|caption|A caption outside a float
        subcaption|{#}|subcaption|The caption of a subfigure
        subfloat|[#]{#}|subfig|A subfigure
        lstinline|{#}|listings|Code in the text
        lstset|{#}|listings|Settings of the listings
        lstinputlisting|[#]{#}|listings|A listing read from a file
        inputminted|{#}{#}|minted|A colored listing read from a file
        enquote|{#}|csquotes|Quoted text
        xspace||xspace|A space when one is needed
        todo|{#}|todonotes|A note in the margin
        lipsum|[#]|lipsum|Text to fill a page
        linenumbers||lineno|Numbers the lines
        affil|{#}|authblk|An author's institute
        affiliation|{#}||An author's institute (journal classes)
        email|{#}||An author's address (journal classes)
        thanks|{#}||A note under the title
        geometry|{#}|geometry|The margins
        pagestyle|{#}||What the pages' heads and feet show
        thispagestyle|{#}||What this page's head and foot show
        pagenumbering|{#}||How pages are numbered
        fancyhead|[#]{#}|fancyhdr|The heads of the pages
        fancyfoot|[#]{#}|fancyhdr|The feet of the pages
        onehalfspacing||setspace|Lines one and a half apart
        doublespacing||setspace|Lines two apart
        singlespacing||setspace|Lines one apart
        theoremstyle|{#}|amsthm|The look of the theorems declared next
        qedhere||amsthm|The end-of-proof sign here
        tikz|{#}|tikz|A drawing in the text
        usetikzlibrary|{#}|tikz|A library of TikZ
        feynmandiagram|{#}|tikz-feynman|A Feynman diagram
        pgfplotsset|{#}|pgfplots|Settings of the plots
        addplot|{#};|pgfplots|A curve
        frametitle|{#}||The title of a slide (beamer)
        usetheme|{#}||The look of the slides (beamer)
        pause|||Shows the rest at the next click (beamer)
        frac|{#}{#}||A fraction
        dfrac|{#}{#}|amsmath|A large fraction
        tfrac|{#}{#}|amsmath|A small fraction
        cfrac|{#}{#}|amsmath|A continued fraction
        nicefrac|{#}{#}|nicefrac,units|A fraction in the text
        sfrac|{#}{#}|xfrac|A fraction in the text
        sqrt|{#}||A root
        binom|{#}{#}|amsmath|A binomial coefficient
        overline|{#}||A line above
        overrightarrow|{#}||An arrow above
        overleftarrow|{#}||An arrow above, to the left
        overbrace|{#}^{#}||A brace above
        underbrace|{#}_{#}||A brace below
        overset|{#}{#}|amsmath|Something above a symbol
        underset|{#}{#}|amsmath|Something below a symbol
        stackrel|{#}{#}||Something above a relation
        substack|{#}|amsmath|Several lines under a sum
        hat|{#}||A hat
        widehat|{#}||A wide hat
        tilde|{#}||A tilde
        widetilde|{#}||A wide tilde
        bar|{#}||A bar: an antiparticle
        vec|{#}||A vector's arrow
        dot|{#}||A dot: a time derivative
        ddot|{#}||Two dots
        dddot|{#}|amsmath|Three dots
        acute|{#}||An acute accent
        grave|{#}||A grave accent
        breve|{#}||A breve
        check|{#}||A caron
        mathrm|{#}||Upright letters: units, words in subscripts
        mathbf|{#}||Bold letters
        mathit|{#}||Italic words
        mathsf|{#}||Sans serif letters
        mathtt|{#}||Typewriter letters
        mathcal|{#}||Script letters: the Lagrangian
        mathnormal|{#}||The usual letters of formulas
        mathbb|{#}|amssymb,amsfonts|Blackboard bold: the sets of numbers
        mathfrak|{#}|amssymb,amsfonts,eufrak|Fraktur letters
        mathscr|{#}|mathrsfs|Ornate script letters
        mathds|{#}|dsfont|Double-stroke letters
        boldsymbol|{#}|amsmath,amssymb,amsbsy|A symbol in bold
        bm|{#}|bm|A symbol in bold
        pmb|{#}|amsmath,amsbsy|A symbol in poor man's bold
        text|{#}|amsmath,amstext|Text in a formula
        mbox|{#}||Text kept on one line
        operatorname|{#}|amsmath|A function name
        displaystyle|||The size of displayed formulas from here
        textstyle|||The size of formulas in the text from here
        scriptstyle|||The size of exponents from here
        left|(#\\right)||A delimiter as high as what follows
        right|||The other delimiter
        middle|||A delimiter between \\left and \\right
        big|||A larger delimiter
        Big|||A larger delimiter still
        bigg|||A larger delimiter still
        Bigg|||The largest delimiter
        bigl|||A larger opening delimiter
        bigr|||A larger closing delimiter
        Bigl|||A larger opening delimiter
        Bigr|||A larger closing delimiter
        limits|||Puts the limits above and below
        nolimits|||Puts the limits beside
        nonumber|||No number for this line
        notag||amsmath|No number for this line
        tag|{#}|amsmath|A number of your own
        intertext|{#}|amsmath|Text between the lines of an alignment
        allowdisplaybreaks||amsmath|Lets long formulas run over the page
        xrightarrow|{#}|amsmath|An arrow as long as what is over it
        xleftarrow|{#}|amsmath|An arrow as long as what is over it
        quad|||A space one em wide
        qquad|||A space two ems wide
        phantom|{#}||The room of something, empty
        not|||Strikes the next relation
        slashed|{#}|slashed|Feynman's slash
        cancel|{#}|cancel|Struck out
        boxed|{#}|amsmath|A framed formula
        bmod|||Modulo, as an operator
        pmod|{#}||Modulo, in parentheses
        num|{#}|siunitx|A number: spaces and errors as they should be
        unit|{#}|siunitx|A unit
        si|{#}|siunitx|A unit (older name of \\unit)
        qty|{#}{#}|siunitx,physics|A number with its unit
        SI|{#}{#}|siunitx|A number with its unit (older name of \\qty)
        qtyrange|{#}{#}{#}|siunitx|A range with its unit
        SIrange|{#}{#}{#}|siunitx|A range with its unit (older name)
        numrange|{#}{#}|siunitx|A range of numbers
        ang|{#}|siunitx|An angle
        sisetup|{#}|siunitx|Settings of numbers and units
        ce|{#}|mhchem|A chemical formula
        dv|{#}{#}|physics|A derivative
        pdv|{#}{#}|physics|A partial derivative
        bra|{#}|physics,braket|A bra
        ket|{#}|physics,braket|A ket
        braket|{#}{#}|physics,braket|A bracket
        abs|{#}|physics|An absolute value
        norm|{#}|physics|A norm
        dd|{#}|physics|A differential
        ev|{#}|physics|A mean value
        vb|{#}|physics|A vector in bold
        tensor|{#}{#}|tensor|A tensor with its indices in order
        """;

    // ------------------------------------------------------------------
    // Environments: "name | after begin | body | package | what it is" (~ for a new line of the body)
    // ------------------------------------------------------------------

    private static final String ENVIRONMENT_TABLE = """
        document||#||The text of the document
        abstract||#||The abstract
        equation||#||A numbered formula
        equation*||#|amsmath|A formula without a number
        align||# &= # \\\\|amsmath|Numbered formulas aligned at &
        align*||# &= # \\\\|amsmath|Formulas aligned at &, no numbers
        gather||# \\\\|amsmath|Numbered formulas, each centered
        gather*||# \\\\|amsmath|Formulas each centered, no numbers
        multline||# \\\\|amsmath|One long formula over lines
        multline*||# \\\\|amsmath|One long formula over lines, no number
        split||# &= # \\\\|amsmath|One formula over aligned lines, one number
        aligned||# &= # \\\\|amsmath|An alignment inside a formula
        gathered||# \\\\|amsmath|Centered lines inside a formula
        alignedat|{#}|#|amsmath|An alignment inside a formula, spaces chosen
        alignat|{#}|#|amsmath|Aligned formulas, spaces chosen
        flalign||# &= #|amsmath|Aligned formulas, to the margins
        subequations||#|amsmath|Formulas numbered 1a, 1b...
        cases||# & # \\\\|amsmath|Cases after a brace
        dcases||# & # \\\\|mathtools|Cases after a brace, large fractions
        matrix||# & # \\\\|amsmath|A matrix
        pmatrix||# & # \\\\|amsmath|A matrix in parentheses
        bmatrix||# & # \\\\|amsmath|A matrix in brackets
        Bmatrix||# & # \\\\|amsmath|A matrix in braces
        vmatrix||# & # \\\\|amsmath|A determinant
        Vmatrix||# & # \\\\|amsmath|A matrix between double bars
        smallmatrix||# & # \\\\|amsmath|A small matrix in the text
        array|{#}|# & # \\\\||A table of formulas
        eqnarray||# &=& #||Aligned formulas, badly spaced: prefer align
        eqnarray*||# &=& #||Aligned formulas, badly spaced: prefer align*
        displaymath||#||A formula without a number
        math||#||A formula in the text
        figure|[htb]|\\centering~#~\\caption{#}~\\label{fig:#}||A figure that floats
        figure*|[tb]|\\centering~#~\\caption{#}~\\label{fig:#}||A figure across the columns
        table|[htb]|\\centering~\\caption{#}~\\label{tab:#}~#||A table that floats
        table*|[tb]|\\centering~\\caption{#}~\\label{tab:#}~#||A table across the columns
        tabular|{#}|# & # \\\\||Rows and columns
        tabular*|{#}{#}|# & # \\\\||Rows and columns to a width
        tabularx|{#}{#}|# & # \\\\|tabularx|Rows and columns, some as wide as needed
        longtable|{#}|# & # \\\\|longtable|A table over pages
        threeparttable||#|threeparttable|A table with notes
        subfigure|[b]{0.48\\textwidth}|#|subcaption|One of several figures side by side
        subtable|[b]{0.48\\textwidth}|#|subcaption|One of several tables side by side
        wrapfigure|{r}{0.4\\textwidth}|#|wrapfig|A figure the text goes around
        itemize||\\item #||A list
        enumerate||\\item #||A numbered list
        description||\\item[#] #||A list of terms
        quote||#||A short quotation
        quotation||#||A long quotation
        verse||#||A poem
        center||#||Centered text
        flushleft||#||Text to the left
        flushright||#||Text to the right
        minipage|{#}|#||A small page in the page
        verbatim||#||Text as typed
        verbatim*||#||Text as typed, spaces shown
        Verbatim||#|fancyvrb|Text as typed, with options
        lstlisting|[language=#]|#|listings|A listing
        minted|{#}|#|minted|A colored listing
        algorithm|[htb]|#|algorithm,algorithm2e|An algorithm that floats
        algorithmic|[1]|\\State #|algpseudocode,algorithmic,algorithmicx|The steps of an algorithm
        proof||#|amsthm|A proof
        thebibliography|{99}|\\bibitem{#} #||The references, typed here
        appendices||#|appendix|Appendices
        multicols|{2}|#|multicol|Several columns
        landscape||#|pdflscape,lscape|A page on its side
        spacing|{#}|#|setspace|Lines further apart
        tikzpicture||#|tikz|A drawing
        feynman||#|tikz-feynman|A Feynman diagram
        axis||\\addplot {#};|pgfplots|A plot
        frame|{#}|#||A slide (beamer)
        block|{#}|#||A framed part of a slide (beamer)
        columns||\\column{0.5\\textwidth}~#||Columns of a slide (beamer)
        titlepage||#||A title page
        letter|{#}|#||A letter
        comment||#|comment,verbatim|Text left out
        """;

    private static final String PACKAGE_TABLE = """
        amsmath|Formulas: align, cases, matrices, \\text
        amssymb|More symbols, blackboard bold
        amsfonts|Blackboard bold and Fraktur
        amsthm|Theorems and proofs
        mathtools|amsmath with more
        graphicx|Pictures
        xcolor|Colors
        booktabs|Clean tables
        multirow|Cells across rows
        tabularx|Tables to a width
        longtable|Tables over pages
        siunitx|Numbers with errors and units
        hyperref|Links, the PDF's outline and properties
        cleveref|References that say what they point to
        url|Addresses
        caption|Captions
        subcaption|Figures side by side
        float|Floats that stay here: [H]
        wrapfig|Figures the text goes around
        geometry|The margins
        fancyhdr|Heads and feet of pages
        setspace|The distance between lines
        enumitem|Lists as you want them
        multicol|Several columns
        listings|Listings of code
        minted|Colored listings (needs Python)
        fancyvrb|Text as typed, with options
        algorithm|Algorithms that float
        algpseudocode|Steps of algorithms
        tikz|Drawings
        tikz-feynman|Feynman diagrams
        pgfplots|Plots
        slashed|Feynman's slash
        bm|Bold symbols
        cancel|Struck-out terms
        physics|Derivatives, bras and kets
        braket|Bras and kets
        tensor|Indices in order
        mhchem|Chemical formulas
        mathrsfs|Ornate script letters
        dsfont|Double-stroke letters
        nicefrac|Fractions in the text
        xfrac|Fractions in the text
        natbib|Citations by author and year
        biblatex|Citations and references, new way
        cite|Citations sorted and shortened
        inputenc|The encoding of the file
        fontenc|The encoding of the fonts
        babel|The language
        csquotes|Quotation marks of the language
        microtype|Better spacing of letters and lines
        lmodern|Latin Modern fonts
        fontspec|Any font (LuaLaTeX, XeLaTeX)
        unicode-math|Formulas in any font (LuaLaTeX, XeLaTeX)
        xspace|A space when one is needed
        todonotes|Notes in the margin
        lipsum|Text to fill a page
        lineno|Line numbers
        authblk|Authors and institutes
        appendix|Appendices
        pdflscape|Pages on their side
        pdfpages|Pages of other PDFs
        threeparttable|Tables with notes
        comment|Text left out
        soul|Highlighted text
        ulem|Struck and underlined text
        """;

    /** What loads what: a class or package, then what comes with it. */
    private static final String LOAD_TABLE = """
        class:article
        class:report
        class:book
        class:letter
        class:scrartcl
        class:scrreprt
        class:scrbook
        class:proc
        class:minimal
        class:standalone
        class:IEEEtran
        class:llncs
        class:elsarticle natbib graphicx
        class:amsart amsmath amsthm amsfonts
        class:amsbook amsmath amsthm amsfonts
        class:memoir booktabs array tabularx
        class:beamer amsmath amssymb amsthm graphicx hyperref xcolor url
        class:revtex4-2 natbib url hyperref amsbsy amstext
        class:revtex4-1 natbib url amsbsy amstext
        amsmath amstext amsbsy amsopn
        mathtools amsmath
        amssymb amsfonts
        physics amsmath
        hyperref url nameref
        tikz graphicx xcolor
        tikz-feynman tikz
        pgfplots tikz
        pgfplotstable pgfplots
        todonotes tikz
        subcaption caption
        siunitx amstext
        algpseudocode algorithmicx
        algorithm float
        pdfpages graphicx
        pdflscape lscape
        unicode-math fontspec amsmath amssymb
        jheppub amsmath amssymb graphicx hyperref natbib url
        feynmp-auto feynmp
        units nicefrac
        epsfig graphicx
        """;

    /** Primitive and plain commands that need nothing said: known, so that the check of unknown words is silent. */
    private static final Set<String> PLAIN = new HashSet<>(List.of(("def let edef gdef xdef relax expandafter csname endcsname"
        + " noexpand global long outer newif if ifx ifnum ifdim ifodd ifmmode ifcase else fi or iftrue iffalse makeatletter"
        + " makeatother newcount newdimen newskip newtoks newbox advance multiply divide the number romannumeral string"
        + " jobname meaning hbox vbox hsize vsize hskip vskip kern raise lower hfil vfil hss vss leavevmode strut null"
        + " raisebox makebox framebox fbox parbox rule dotfill hrulefill protect ensuremath newlength settowidth settoheight"
        + " newcounter refstepcounter thepage thesection thesubsection thefigure thetable theequation theenumi labelenumi"
        + " parindent parskip topmargin oddsidemargin evensidemargin headheight headsep footskip marginparwidth paperwidth"
        + " paperheight columnsep tabcolsep arraystretch arraycolsep itemsep parsep topsep partopsep fboxsep fboxrule"
        + " abovecaptionskip belowcaptionskip intextsep textfloatsep floatsep AtBeginDocument AtEndDocument RequirePackage"
        + " ProvidesPackage ProvidesClass NeedsTeXFormat LoadClass DeclareOption ProcessOptions ExecuteOptions PassOptionsToPackage"
        + " PassOptionsToClass newblock bibname refname contentsname figurename tablename abstractname appendixname indexname"
        + " listfigurename listtablename chaptername partname nocite addcontentsline addtocontents phantomsection markboth"
        + " markright pagecolor normalfont selectfont fontfamily fontseries fontshape fontsize usefont fontencoding em it bf rm sf"
        + " tt sc sl cal mit centerline rightline leftline allowbreak nobreak break penalty sloppy fussy samepage nopagebreak"
        + " nolinebreak frenchspacing nonfrenchspacing hyphenation discretionary obeylines ignorespaces ignorespacesafterend"
        + " unskip aa AA ae AE oe OE o O l L ss i j dag ddag textdagger textdaggerdbl textbackslash textasciitilde"
        + " textasciicircum textbar textless textgreater textendash textemdash textquoteleft textquoteright textquotedblleft"
        + " textquotedblright textbullet textregistered texttrademark textdegree textmu textperiodcentered textcelsius"
        + " sin cos tan cot sec csc arcsin arccos arctan sinh cosh tanh coth exp log ln lg lim limsup liminf max min sup inf det"
        + " dim ker arg deg gcd hom Pr mod mathop mathbin mathrel mathopen mathclose mathpunct mathord mathinner mathchoice"
        + " nulldelimiterspace mskip mkern thinspace enspace enskip negthinspace negmedspace negthickspace medspace thickspace"
        + " lefteqn scriptscriptstyle mathstrut vphantom hphantom smash joinrel bigm Bigm biggm Biggm biggl biggr Biggl Biggr"
        + " vline tabularnewline extracolsep newcolumntype arrayrulewidth doublerulesep shortstack footnotemark footnotetext"
        + " marginpar reversemarginpar makeindex index printindex glossary makeglossary endinput listfiles"
        + " savebox usebox sbox newsavebox and endgraf bgroup egroup begingroup endgroup aftergroup futurelet"
        + " State If ElsIf Else EndIf For ForAll EndFor While EndWhile Repeat Until Loop EndLoop Require Ensure Return Comment"
        + " Procedure EndProcedure Function EndFunction Call Statex column onslide only uncover alert structure institute"
        + " subtitle logo insertframenumber usecolortheme usefonttheme useoutertheme useinnertheme setbeamertemplate"
        + " setbeamercolor setbeamerfont setbeamersize node draw fill path coordinate foreach"
        + " vertex diagram clip shade filldraw tikzset qed signature address opening closing encl cc ps"
        + " preprint collaboration noaffiliation pacs keywords acknowledgments acknowledgements orcid"
        + " hypertarget hyperlink hyperref pdfbookmark pdfoutput pdfinfo pdfcompresslevel DeclareGraphicsExtensions"
        + " DeclareGraphicsRule setkeys DeclareSIUnit SIlist qtylist numlist selectlanguage foreignlanguage"
        + " citealp citealt citeauthor citeyear citeyearpar Citet Citep citenum defcitealias footcite fullcite").split(" ")));

    static {
        for (String[] g : SYMBOL_TABLE) {
            for (String line : g[1].split("\n")) {
                final String[] f = line.strip().split(" ");
                if (f.length >= 3) {
                    final Kind k = switch (f[2]) {
                        case "b" -> Kind.BIN;
                        case "r" -> Kind.REL;
                        case "p" -> Kind.OP;
                        case "(" -> Kind.OPEN;
                        case ")" -> Kind.CLOSE;
                        case "i" -> Kind.INNER;
                        case "," -> Kind.PUNCT;
                        default -> Kind.ORD;
                    };
                    SYMBOLS.put(f[0], new Symbol(f[0], f[1].codePointAt(0), k, g[0], f.length > 3 ? f[3] : ""));
                }
            }
        }
        for (String line : COMMAND_TABLE.split("\n")) {
            final String[] f = split(line, 4);
            if (f != null) {
                COMMANDS.put(f[0], new Command(f[0], f[1], f[2], f[3]));
            }
        }
        for (String line : ENVIRONMENT_TABLE.split("\n")) {
            final String[] f = split(line, 5);
            if (f != null) {
                ENVIRONMENTS.put(f[0], new Environment(f[0], f[1], f[2].replace('~', '\n'), f[3], f[4]));
            }
        }
        for (String line : PACKAGE_TABLE.split("\n")) {
            final String[] f = split(line, 2);
            if (f != null) {
                PACKAGES.put(f[0], new Package(f[0], f[1]));
            }
        }
        for (String line : LOAD_TABLE.split("\n")) {
            final String[] f = line.strip().split(" ");
            if (!f[0].isEmpty()) {
                LOADS.put(f[0], List.of(f).subList(1, f.length));
            }
        }
    }

    /** The fields of a table's line, or null when it is not one. */
    private static String[] split(String line, int n) {
        final String s = line.strip();
        if (s.isEmpty()) {
            return null;
        }
        final String[] f = s.split("\\|", n);
        return f.length == n ? f : null;
    }
}
