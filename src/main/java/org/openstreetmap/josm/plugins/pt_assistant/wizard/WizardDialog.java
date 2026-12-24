// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

import org.openstreetmap.josm.tools.Logging;

/**
 * Leads the mapper through some pages, forth and back. The last one lists what will change; only then it is done, so
 * that closing the window before leaves everything as it was.
 */
public final class WizardDialog extends JDialog {

    private final transient List<WizardPage> pages;
    private final List<JLabel> steps = new ArrayList<>();
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final JTextArea summary = text("");
    private final JButton back = new JButton(tr("Back"));
    private final JButton next = new JButton(tr("Next"));
    private final transient Runnable whenFinished;
    private int current;

    /**
     * Creates the dialog.
     *
     * @param owner the window it belongs to
     * @param title its title
     * @param pages the pages, without the summary
     * @param whenFinished what to do after the changes were made
     */
    public WizardDialog(Window owner, String title, List<WizardPage> pages, Runnable whenFinished) {
        super(owner, title, ModalityType.APPLICATION_MODAL);
        this.pages = pages;
        this.whenFinished = whenFinished;
        Box list = Box.createVerticalBox();
        list.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 16));
        for (WizardPage page : pages) {
            addPage(list, page.getTitle(), new JScrollPane(page.getComponent()));
        }
        addPage(list, tr("Summary"), new JScrollPane(summary));
        content.setPreferredSize(new Dimension(640, 480));

        JButton cancel = new JButton(tr("Cancel"));
        cancel.addActionListener(e -> dispose());
        back.addActionListener(e -> show(current - 1));
        next.addActionListener(e -> {
            if (current == pages.size()) {
                finish();
            } else {
                show(current + 1);
            }
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(back);
        buttons.add(next);
        buttons.add(cancel);
        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        root.add(list, BorderLayout.WEST);
        root.add(content, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().setDefaultButton(next);
        show(0);
        pack();
        setLocationRelativeTo(owner);
    }

    private void addPage(Box list, String title, JScrollPane page) {
        JLabel step = new JLabel(title);
        step.setBorder(BorderFactory.createEmptyBorder(3, 0, 3, 0));
        // as wide as in bold, so that the pages stay where they are
        step.setFont(step.getFont().deriveFont(Font.BOLD));
        step.setPreferredSize(step.getPreferredSize());
        steps.add(step);
        list.add(step);
        page.setBorder(BorderFactory.createEtchedBorder());
        page.getVerticalScrollBar().setUnitIncrement(16);
        content.add(page, String.valueOf(steps.size() - 1));
    }

    private void show(int page) {
        current = page;
        for (int i = 0; i < steps.size(); i++) {
            steps.get(i).setFont(steps.get(i).getFont().deriveFont(i == page ? Font.BOLD : Font.PLAIN));
        }
        boolean last = page == pages.size();
        if (last) {
            List<WizardPage.Change> changes = changes(pages);
            summary.setText(changes.isEmpty() ? tr("Everything is already as you want it. Nothing will change.")
                : tr("This will be changed when you click Finish:") + "\n\n" + changes.stream()
                    .map(c -> "•  " + c.text()).collect(Collectors.joining("\n")));
            summary.setCaretPosition(0);
        }
        back.setEnabled(page > 0);
        next.setText(last ? tr("Finish") : tr("Next"));
        cards.show(content, String.valueOf(page));
    }

    private void finish() {
        List<WizardPage.Change> changes = changes(pages);
        dispose();
        apply(changes);
        whenFinished.run();
    }

    /** Returns what the pages want to change, in their order. */
    static List<WizardPage.Change> changes(List<WizardPage> pages) {
        return pages.stream().flatMap(p -> p.getChanges().stream()).collect(Collectors.toList());
    }

    /** Makes the changes. One that fails does not keep the others from being made. */
    static void apply(List<WizardPage.Change> changes) {
        for (WizardPage.Change change : changes) {
            try {
                change.apply().run();
            } catch (RuntimeException e) {
                Logging.error("PT Wizard: " + change.text());
                Logging.error(e);
            }
        }
    }

    /**
     * Returns a text that wraps and cannot be edited.
     *
     * @param text the text
     * @return a component that shows it
     */
    public static JTextArea text(String text) {
        JTextArea area = new JTextArea(text);
        area.setFont(new JLabel().getFont().deriveFont(Font.PLAIN));
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setEditable(false);
        area.setOpaque(false);
        area.setFocusable(false);
        area.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        return area;
    }
}
