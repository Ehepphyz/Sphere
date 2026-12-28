package com.sphere.core.hepstats.ui;

import com.sphere.core.hepstats.Catalog;
import com.sphere.core.hepstats.Catalog.Entry;
import com.sphere.core.hepstats.HepstatsCode;
import com.sphere.core.hepstats.HepstatsCode.Lang;
import com.sphere.core.hepstats.HepstatsSettings;
import com.sphere.core.hepstats.HepstatsSettings.Context;
import com.sphere.core.hepstats.Pointed;
import com.sphere.core.hepstats.Sample;
import com.sphere.fonts.FontLoader;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

/**
 * The Hepstats window: the whole catalog, with what each place of Sphere shows ticked (plots, trees, the SNN, charts,
 * code), searched, an entry's parameters chosen, its result on the data pointed at, and its code in C++, as a ROOT
 * macro, in Python and in Julia, put into SphereCoder or into a new program.
 */
public final class HepstatsWindow extends JFrame {

    private static final long serialVersionUID = 1L;
    private static HepstatsWindow instance;

    /** Opens the window (or brings it forward) on a place, the data given (null: the example) and an entry. */
    public static void open(Context context, Sample sample, String entryId) {
        SwingUtilities.invokeLater(() -> {
            if (instance == null) {
                instance = new HepstatsWindow();
            }
            instance.focus(context, sample, entryId);
        });
    }

    private Context place = Context.PLOT;
    private transient Sample sample;
    private transient Entry entry;
    private final transient List<Entry> rows = new ArrayList<>();

    private final JComboBox<Context> places = new JComboBox<>(Context.values());
    private final JComboBox<String> branches = new JComboBox<>();
    private final JTextField search = new JTextField(18);
    private final JCheckBox shownOnly = new JCheckBox("Shown only");
    private final Rows model = new Rows();
    private final JTable table = new JTable(model);
    private final JLabel title = new JLabel(" ");
    private final JTextArea help = new JTextArea(3, 40);
    private final Params params = new Params();
    private final JTable paramTable = new JTable(params);
    private final JTextArea result = new JTextArea(5, 40);
    private final JTabbedPane codes = new JTabbedPane();
    private final transient List<JTextArea> codeAreas = new ArrayList<>();
    private final JLabel data = new JLabel(" ");
    private final JLabel placeHelp = new JLabel(" ");

    private HepstatsWindow() {
        super("Hepstats");
        setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        final Font ui = FontLoader.getGlobalFont(Font.PLAIN, 12);
        final Font mono = FontLoader.getTerminalFont(Font.PLAIN, 12);

        // ---- the top: which place, which branch, what words
        final JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        top.add(new JLabel("What"));
        top.add(places);
        top.add(new JLabel("shows"));
        branches.addItem("All branches");
        for (Catalog.Branch b : Catalog.Branch.values()) {
            branches.addItem(b.title);
        }
        top.add(branches);
        top.add(new JLabel("Search"));
        top.add(search);
        top.add(shownOnly);
        final JButton bulk = new JButton("Tick…");
        bulk.addActionListener(e -> bulkMenu(bulk));
        top.add(bulk);
        places.addActionListener(e -> {
            place = (Context) places.getSelectedItem();
            placeHelp.setText(place.help);
            refill();
        });
        branches.addActionListener(e -> refill());
        shownOnly.addActionListener(e -> refill());
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                refill();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                refill();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                refill();
            }
        });

        // ---- the list
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(22);
        table.getColumnModel().getColumn(0).setMaxWidth(56);
        table.getColumnModel().getColumn(1).setPreferredWidth(220);
        table.getColumnModel().getColumn(2).setPreferredWidth(170);
        table.getColumnModel().getColumn(3).setPreferredWidth(120);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                final int r = table.getSelectedRow();
                show(r < 0 || r >= rows.size() ? null : rows.get(r));
            }
        });
        final JScrollPane list = new JScrollPane(table);
        list.setPreferredSize(new Dimension(560, 520));

        // ---- the entry
        title.setFont(FontLoader.getGlobalFont(Font.BOLD, 15));
        help.setLineWrap(true);
        help.setWrapStyleWord(true);
        help.setEditable(false);
        help.setOpaque(false);
        help.setFont(ui);
        paramTable.setRowHeight(22);
        paramTable.getColumnModel().getColumn(0).setPreferredWidth(90);
        paramTable.getColumnModel().getColumn(1).setPreferredWidth(170);
        paramTable.getColumnModel().getColumn(2).setPreferredWidth(260);
        final JScrollPane paramScroll = new JScrollPane(paramTable);
        paramScroll.setPreferredSize(new Dimension(520, 120));
        result.setEditable(false);
        result.setFont(mono);
        result.setLineWrap(true);
        for (Lang l : Lang.values()) {
            final JTextArea a = new JTextArea(12, 60);
            a.setEditable(false);
            a.setFont(mono);
            a.setTabSize(4);
            codeAreas.add(a);
            codes.addTab(l.title, new JScrollPane(a));
        }
        final JButton compute = new JButton("Compute");
        compute.addActionListener(e -> compute());
        final JButton defaults = new JButton("Default parameters");
        defaults.addActionListener(e -> {
            if (entry != null) {
                for (Catalog.Param p : entry.params()) {
                    HepstatsSettings.setParam(entry, p.name, null);
                }
                show(entry);
            }
        });
        final JButton copyCode = new JButton("Copy the code");
        copyCode.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
            .setContents(new StringSelection(codeAreas.get(codes.getSelectedIndex()).getText()), null));
        final JButton insert = new JButton("Into SphereCoder at the caret");
        insert.addActionListener(e -> {
            if (entry != null) {
                HepstatsMenu.insertIntoCoder(List.of(entry), sample, Lang.values()[codes.getSelectedIndex()], entry.id);
            }
        });
        final JButton program = new JButton("New program");
        program.addActionListener(e -> {
            if (entry != null) {
                HepstatsMenu.newProgram(List.of(entry), sample, Lang.values()[codes.getSelectedIndex()],
                    com.sphere.core.fs.WorkingDirectory.get(), "hepstats_" + entry.id);
            }
        });
        final JButton insertAll = new JButton("All that is ticked, into SphereCoder");
        insertAll.addActionListener(e -> HepstatsMenu.insertIntoCoder(HepstatsSettings.selected(place), sample,
            Lang.values()[codes.getSelectedIndex()], place.key));

        final JPanel details = new JPanel();
        details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
        details.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        details.add(left(title));
        details.add(left(help));
        details.add(Box.createVerticalStrut(6));
        details.add(left(new JLabel("Parameters (the value column is yours to change; it is kept)")));
        details.add(left(paramScroll));
        details.add(left(row(compute, defaults)));
        details.add(left(new JScrollPane(result)));
        details.add(Box.createVerticalStrut(6));
        details.add(left(codes));
        details.add(left(row(copyCode, insert, program, insertAll)));

        // ---- the data
        final JButton example = new JButton("Use the example");
        example.addActionListener(e -> useSample(null));
        final JButton pointed = new JButton("Use what the mouse pointed at");
        pointed.addActionListener(e -> {
            if (Pointed.sample() == null) {
                data.setText("The mouse has pointed at nothing yet: hover a plot, a branch, an SNN arrow or a chart.");
            } else {
                useSample(Pointed.sample());
            }
        });
        final JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        bottom.add(placeHelp, BorderLayout.NORTH);
        bottom.add(data, BorderLayout.CENTER);
        bottom.add(row(example, pointed), BorderLayout.EAST);

        final JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, list, new JScrollPane(details));
        split.setResizeWeight(0.45);
        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(top, BorderLayout.NORTH);
        getContentPane().add(split, BorderLayout.CENTER);
        getContentPane().add(bottom, BorderLayout.SOUTH);
        setSize(new Dimension(1280, 780));
        setLocationByPlatform(true);
        HepstatsSettings.addListener(() -> SwingUtilities.invokeLater(() -> {
            model.fireTableDataChanged();
        }));
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(LEFT_ALIGNMENT);
        return c;
    }

    private static JPanel row(JComponent... cs) {
        final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        for (JComponent c : cs) {
            p.add(c);
        }
        return p;
    }

    private void focus(Context c, Sample s, String id) {
        if (c != null) {
            places.setSelectedItem(c);
        }
        place = (Context) places.getSelectedItem();
        placeHelp.setText(place.help);
        useSample(s);
        refill();
        if (id != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).id.equals(id)) {
                    table.getSelectionModel().setSelectionInterval(i, i);
                    table.scrollRectToVisible(table.getCellRect(i, 0, true));
                }
            }
        }
        setVisible(true);
        toFront();
    }

    private void useSample(Sample s) {
        sample = s == null || s.isEmpty() ? null : s;
        data.setText(sample == null ? "Data: the example (60 values, their histogram, 8 points, a function, and a second"
            + " sample to compare with)" : "Data: " + sample.summary()
            + (Pointed.sample() == sample && Pointed.where() != null ? "  (pointed at in " + Pointed.where() + ")" : ""));
        if (entry != null) {
            show(entry);
        }
    }

    private Sample dataFor(Entry e) {
        if (sample != null && (e.appliesTo(sample) || e.worksOnNumbers())) {
            return sample;
        }
        return e.worksOnNumbers() ? Sample.none() : Sample.example();
    }

    private void refill() {
        final Entry was = entry;
        rows.clear();
        final String words = search.getText().trim();
        final int b = branches.getSelectedIndex();
        final List<Entry> pool = words.isEmpty() ? Catalog.all() : Catalog.find(words);
        for (Entry e : pool) {
            if (b > 0 && e.branch != Catalog.Branch.values()[b - 1]) {
                continue;
            }
            if (shownOnly.isSelected() && !HepstatsSettings.isSelected(place, e.id)) {
                continue;
            }
            rows.add(e);
        }
        model.fireTableDataChanged();
        if (was != null && rows.contains(was)) {
            final int i = rows.indexOf(was);
            table.getSelectionModel().setSelectionInterval(i, i);
        }
        setTitle("Hepstats: " + HepstatsSettings.ids(place).size() + " of " + Catalog.all().size() + " shown in "
            + place.title.toLowerCase(Locale.ROOT));
    }

    private void bulkMenu(JComponent at) {
        final JPopupMenu p = new JPopupMenu();
        final JMenuItem all = new JMenuItem("Tick all that are listed");
        all.addActionListener(e -> HepstatsSettings.change(place, rows, true));
        p.add(all);
        final JMenuItem none = new JMenuItem("Untick all that are listed");
        none.addActionListener(e -> HepstatsSettings.change(place, rows, false));
        p.add(none);
        p.addSeparator();
        final JMenuItem reset = new JMenuItem("Sphere's choice for " + place.title.toLowerCase(Locale.ROOT));
        reset.addActionListener(e -> HepstatsSettings.reset(place));
        p.add(reset);
        p.show(at, 0, at.getHeight());
    }

    private void show(Entry e) {
        entry = e;
        params.fireTableDataChanged();
        if (e == null) {
            title.setText(" ");
            help.setText("");
            result.setText("");
            for (JTextArea a : codeAreas) {
                a.setText("");
            }
            return;
        }
        title.setText(e.title + "   (" + e.id + ")");
        help.setText(e.help + (e.reads().isEmpty() ? "" : "\nReads " + e.needs() + (e.worksOnNumbers()
            ? ", or works on its parameters." : ".")));
        final Sample d = dataFor(e);
        final Lang[] langs = Lang.values();
        for (int i = 0; i < langs.length; i++) {
            String code;
            try {
                code = HepstatsCode.block(langs[i], List.of(e), d, HepstatsSettings.given(), false);
            } catch (RuntimeException x) {
                code = "(" + x.getMessage() + ")";
            }
            codeAreas.get(i).setText(code);
            codeAreas.get(i).setCaretPosition(0);
        }
        if (!e.isSlow() || d.size() <= HepstatsLens.SLOW_LIMIT) {
            compute();
        } else {
            result.setText("A large sample: Compute takes a while.");
        }
    }

    private void compute() {
        final Entry e = entry;
        if (e == null) {
            return;
        }
        final Sample d = dataFor(e);
        result.setText("Computing " + e.title + "…");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() {
                final Map<String, String> given = HepstatsSettings.params(e);
                try {
                    final Object r = e.compute(d, given);
                    final Catalog.Line l = e.line(d, given);
                    final String full = Catalog.text(r);
                    return (d == Sample.example() ? "On the example: " : d.isEmpty() ? "" : "On " + d.name + ": ")
                        + l.text() + (full.equals(l.text()) ? "" : "\n" + full);
                } catch (Exception | StackOverflowError x) {
                    return "Not computed: " + x.getMessage();
                }
            }

            @Override
            protected void done() {
                if (entry == e) {
                    try {
                        result.setText(get());
                    } catch (Exception x) {
                        result.setText("Not computed: " + x.getMessage());
                    }
                    result.setCaretPosition(0);
                }
            }
        }.execute();
    }

    // ---- the tables -----------------------------------------------------------------------------------------------------

    private final class Rows extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final String[] names = {"Shown", "Entry", "Branch", "Reads"};

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return names.length;
        }

        @Override
        public String getColumnName(int c) {
            return names[c];
        }

        @Override
        public Class<?> getColumnClass(int c) {
            return c == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int r, int c) {
            return c == 0;
        }

        @Override
        public Object getValueAt(int r, int c) {
            final Entry e = rows.get(r);
            return switch (c) {
                case 0 -> HepstatsSettings.isSelected(place, e.id);
                case 1 -> e.title;
                case 2 -> e.branch.title;
                default -> e.reads().isEmpty() ? "numbers" : e.needs();
            };
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            if (c == 0 && r < rows.size()) {
                HepstatsSettings.change(place, List.of(rows.get(r)), Boolean.TRUE.equals(v));
                setTitle("Hepstats: " + HepstatsSettings.ids(place).size() + " of " + Catalog.all().size() + " shown in "
                    + place.title.toLowerCase(Locale.ROOT));
            }
        }
    }

    private final class Params extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final String[] names = {"Parameter", "Value", "What it is"};

        @Override
        public int getRowCount() {
            return entry == null ? 0 : entry.params().size();
        }

        @Override
        public int getColumnCount() {
            return names.length;
        }

        @Override
        public String getColumnName(int c) {
            return names[c];
        }

        /** A value taken from the plot is the mouse's, not the table's. */
        private String pointed(int r) {
            return entry.params().get(r).from(dataFor(entry));
        }

        @Override
        public boolean isCellEditable(int r, int c) {
            return c == 1 && entry != null && pointed(r) == null;
        }

        @Override
        public Object getValueAt(int r, int c) {
            final Catalog.Param p = entry.params().get(r);
            return switch (c) {
                case 0 -> p.name;
                case 1 -> pointed(r) != null ? pointed(r) : HepstatsSettings.params(entry).getOrDefault(p.name, p.value);
                default -> (pointed(r) != null ? "from the plot ('Use the example' frees it): " : "") + p.help
                    + (p.choices.isEmpty() ? "" : " (" + String.join(", ", p.choices) + ")")
                    + (p.bind() == null || pointed(r) != null ? "" : "; on a plot: " + p.bind().help);
            };
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            if (entry == null || c != 1) {
                return;
            }
            final Catalog.Param p = entry.params().get(r);
            final String value = v == null ? "" : v.toString().trim();
            if (!p.choices.isEmpty() && !value.isEmpty() && !p.choices.contains(value)) {
                result.setText(p.name + " takes " + String.join(", ", p.choices));
                return;
            }
            try {
                if (!value.isEmpty()) {
                    switch (p.type) {
                        case NUMBER, INTEGER -> Catalog.number(value);
                        case VECTOR -> Catalog.vector(value);
                        case MATRIX -> Catalog.matrix(value);
                        default -> {
                        }
                    }
                }
            } catch (IllegalArgumentException x) {
                result.setText(x.getMessage());
                return;
            }
            HepstatsSettings.setParam(entry, p.name, value);
            show(entry);
        }
    }
}
