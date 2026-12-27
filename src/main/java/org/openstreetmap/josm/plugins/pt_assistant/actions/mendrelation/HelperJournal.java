// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.preferences.EnumProperty;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.util.GuiHelper;

/**
 * What the routing helper did to the map data on its own during one run, and why.
 *
 * <p>The helper downloads, splits ways, and adds, removes and reorders members without being asked, or as a
 * consequence the mapper may not expect of something they chose. Each of those steps is written here with its
 * reason, so the mapper is not left wondering why it happened. What the mapper chose themselves is no news to
 * them: it is counted in the totals ({@link #BY_MAPPER}) and gets no line. How much is kept depends on the
 * {@link Verbosity}: nothing, each change with its reason, or also the decisions that led to it.
 */
public final class HelperJournal {

    /** How much the routing helper explains. */
    public enum Verbosity {
        /** Nothing is explained. */
        OFF,
        /** Each change the helper made on its own, with its reason. */
        BRIEF,
        /** Those changes, and the decisions behind them. */
        DETAILED;

        /** Returns the name of this level, for the mapper. */
        public String label() {
            return switch (this) {
                case OFF -> tr("Off");
                case BRIEF -> tr("Brief");
                default -> tr("Detailed");
            };
        }

        @Override
        public String toString() {
            return label();
        }
    }

    /** What an entry is about. */
    public enum Kind {
        /** Data was downloaded. */
        DOWNLOAD(false),
        /** A way was split. */
        SPLIT(true),
        /** Ways were added to the route. */
        ADDED(false),
        /** Ways were removed from the route. */
        REMOVED(true),
        /** Members of the route were put in another order. */
        REORDERED(true),
        /** A tag was set on a way. */
        TAGS(true),
        /** Relations other than the route were changed. */
        OTHER_RELATIONS(true),
        /** A gap was left as it is. */
        SKIPPED(false),
        /** Why the helper proposes, prefers or leaves out something. */
        DECISION(false),
        /** The map view, the selection or the active layer changed. */
        VIEW(false),
        /** The run ended. */
        END(true);

        private final boolean bubble;

        Kind(boolean bubble) {
            this.bubble = bubble;
        }

        /** Returns whether the mapper also gets a notification bubble for this kind of entry. */
        public boolean raisesBubble() {
            return bubble;
        }
    }

    /**
     * One line of the journal.
     *
     * @param kind what it is about
     * @param what what the helper did
     * @param why the reason, or {@code null} when none was recorded
     */
    public record Entry(Kind kind, String what, String why) {
        /** Returns the line as the mapper reads it. */
        public String text() {
            return why == null || why.isBlank() ? what : what + " — " + why;
        }
    }

    /**
     * The reason to give to {@link #changed(Kind, int, String, Supplier)} for a change the mapper chose themselves:
     * it counts in the totals and leaves no line and no bubble.
     */
    public static final Supplier<String> BY_MAPPER = () -> "";

    /** The preference that holds the level. */
    public static final EnumProperty<Verbosity> LEVEL =
        new EnumProperty<>("pt_assistant.routing-helper.explain", Verbosity.class, Verbosity.BRIEF);

    private final List<Entry> entries = new ArrayList<>();
    private final Map<Kind, Integer> totals = new EnumMap<>(Kind.class);
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private Supplier<Verbosity> level = LEVEL::get;
    private Consumer<String> bubbles = HelperJournal::showBubble;

    private final Set<String> told = new HashSet<>();
    private int quiet;
    private int batchDepth;
    private String batchLabel;
    private final Map<Kind, Integer> batchCounts = new EnumMap<>(Kind.class);
    private boolean finished;
    private Relation route;

    /** Sets the route this journal is about, so that its panel goes when the editor of that route is closed. */
    public HelperJournal withRoute(Relation about) {
        route = about;
        return this;
    }

    /** Returns the route this journal is about, or null if that was not told. */
    public Relation route() {
        return route;
    }

    /** Returns the level in use right now. */
    public Verbosity verbosity() {
        Verbosity v = level.get();
        return v == null ? Verbosity.OFF : v;
    }

    /**
     * Uses another source for the level than the preference.
     *
     * @param level gives the level each time something is recorded
     * @return this journal
     */
    public HelperJournal withVerbosity(Supplier<Verbosity> level) {
        this.level = level;
        return this;
    }

    /**
     * Sends the notification bubbles somewhere else than to the screen.
     *
     * @param bubbles receives the text of each bubble
     * @return this journal
     */
    public HelperJournal withBubbles(Consumer<String> bubbles) {
        this.bubbles = bubbles;
        return this;
    }

    /**
     * Records a change the helper made to the data.
     *
     * @param kind what was changed
     * @param count how many ways, downloads or relations it concerns; added to the totals
     * @param what what was done, one sentence without a full stop
     * @param why gives the reason; only asked when a line is written. May be {@code null}. {@link #BY_MAPPER}:
     *        the mapper chose it, so it is only counted.
     */
    public void changed(Kind kind, int count, String what, Supplier<String> why) {
        if (quiet > 0) {
            return;
        }
        totals.merge(kind, count, Integer::sum);
        totals.remove(kind, 0);
        if (why == BY_MAPPER) {
            return;
        }
        Verbosity v = verbosity();
        if (v == Verbosity.OFF) {
            return;
        }
        if (batchDepth > 0) {
            batchCounts.merge(kind, count, Integer::sum);
            batchCounts.remove(kind, 0);
            if (v == Verbosity.BRIEF) {
                return;
            }
        }
        String reason = why != null ? why.get() : null;
        Entry entry = new Entry(kind, what, reason);
        add(entry);
        if (kind.raisesBubble() && batchDepth == 0) {
            bubbles.accept(entry.text());
        }
    }

    /**
     * Records a change without a reason.
     *
     * @param kind what was changed
     * @param count how many ways, downloads or relations it concerns
     * @param what what was done
     */
    public void changed(Kind kind, int count, String what) {
        changed(kind, count, what, null);
    }

    /**
     * Records why the helper decided something. Only kept at {@link Verbosity#DETAILED}.
     *
     * @param kind what it is about, usually {@link Kind#DECISION} or {@link Kind#VIEW}
     * @param text gives the explanation; only asked when it is kept
     */
    public void reasoned(Kind kind, Supplier<String> text) {
        if (quiet == 0 && verbosity() == Verbosity.DETAILED) {
            add(new Entry(kind, text.get(), null));
        }
    }

    /**
     * Records why the helper decided something, unless the very same line is in the journal already: the helper
     * looks at the same junction again after each download. Only kept at {@link Verbosity#DETAILED}.
     *
     * @param kind what it is about
     * @param text gives the explanation; only asked when the level shows it
     */
    public void reasonedOnce(Kind kind, Supplier<String> text) {
        if (quiet == 0 && verbosity() == Verbosity.DETAILED) {
            String line = text.get();
            if (told.add(line)) {
                add(new Entry(kind, line, null));
            }
        }
    }

    /**
     * Runs a step that is part of a change already recorded, so that it leaves no line and no count of its own.
     *
     * @param step what to run
     */
    public void quietly(Runnable step) {
        quiet++;
        try {
            step.run();
        } finally {
            quiet--;
        }
    }

    /**
     * Records a line that sums up what the lines after it are about, and raises a bubble for it.
     *
     * @param text the line
     */
    public void summary(String text) {
        if (quiet > 0 || verbosity() == Verbosity.OFF) {
            return;
        }
        add(new Entry(Kind.DECISION, text, null));
        if (batchDepth == 0) {
            bubbles.accept(text);
        }
    }

    /**
     * Starts a run of steps the helper takes without asking. At {@link Verbosity#BRIEF} they are
     * counted and reported as one line by {@link #endBatch()}.
     *
     * @param label what the steps are for, such as "Brought the members in line with the GPX track"
     */
    public void batch(String label) {
        if (batchDepth++ == 0) {
            batchLabel = label;
            batchCounts.clear();
        }
    }

    /** Ends every run of steps that is still open, so that a step that failed half-way cannot hide what follows. */
    public void closeBatches() {
        if (batchDepth > 0) {
            batchDepth = 1;
            endBatch();
        }
    }

    /** Ends the run of steps started by {@link #batch(String)} and reports what it did. */
    public void endBatch() {
        if (batchDepth == 0 || --batchDepth > 0) {
            return;
        }
        if (batchCounts.isEmpty() || verbosity() == Verbosity.OFF) {
            return;
        }
        boolean bubble = batchCounts.keySet().stream().anyMatch(Kind::raisesBubble);
        Entry entry = new Entry(Kind.DECISION, batchLabel + ": " + describe(batchCounts), null);
        batchCounts.clear();
        add(entry);
        if (bubble) {
            bubbles.accept(entry.text());
        }
    }

    /**
     * Records that the run ended, with the totals of what it changed. Only the first call counts.
     *
     * @param reason why the helper stopped
     */
    public void finish(String reason) {
        if (finished) {
            return;
        }
        downloading(false);
        finished = true;
        batchDepth = 0;
        if (verbosity() == Verbosity.OFF) {
            return;
        }
        String done = totals.isEmpty() ? tr("nothing was changed") : describe(totals);
        Entry entry = new Entry(Kind.END, tr("Routing helper stopped: {0}. In total: {1}", reason, done), null);
        add(entry);
        bubbles.accept(entry.text());
    }

    /** Returns whether {@link #finish(String)} was called. */
    public boolean isFinished() {
        return finished;
    }

    /** Returns the lines recorded so far, oldest first. */
    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /**
     * Counts how many changes of the given kind the journal recorded during this run.
     *
     * @param kind a kind of change
     * @return how many ways, downloads or relations were changed that way during this run, at any level
     */
    public int total(Kind kind) {
        return totals.getOrDefault(kind, 0);
    }

    /** Returns all lines as text, one on each line. */
    public String text() {
        StringBuilder sb = new StringBuilder();
        for (Entry entry : entries) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(entry.text());
        }
        return sb.toString();
    }

    /**
     * Adds a listener that is run after each new journal line.
     *
     * @param listener called after each new line
     */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    /**
     * Removes a listener that was added before.
     *
     * @param listener no longer called
     */
    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private String progress;

    /**
     * Sets the text that tells how far the route is, for the panel to show.
     *
     * @param text how far the route is, for the panel to show; null when nothing can be told
     */
    public void progress(String text) {
        if (!java.util.Objects.equals(progress, text)) {
            progress = text;
            listeners.forEach(Runnable::run);
        }
    }

    /** Returns how far the route is, as last told; null when unknown. */
    public String progress() {
        return progress;
    }

    private boolean downloading;

    /**
     * Sets whether the helper waits for a download, for the panel to show.
     *
     * @param now whether a download runs now; not used any more once the run ended
     */
    public void downloading(boolean now) {
        if (downloading != now && !finished) {
            downloading = now;
            listeners.forEach(Runnable::run);
        }
    }

    /** Returns whether the helper waits for a download. */
    public boolean isDownloading() {
        return downloading;
    }

    private void add(Entry entry) {
        entries.add(entry);
        listeners.forEach(Runnable::run);
    }

    private static String describe(Map<Kind, Integer> counts) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<Kind, Integer> e : counts.entrySet()) {
            int n = e.getValue();
            switch (e.getKey()) {
                case DOWNLOAD -> parts.add(trn("{0} download", "{0} downloads", n, n));
                case SPLIT -> parts.add(trn("{0} way split", "{0} ways split", n, n));
                case ADDED -> parts.add(trn("{0} way added", "{0} ways added", n, n));
                case REMOVED -> parts.add(trn("{0} way removed", "{0} ways removed", n, n));
                case REORDERED -> parts.add(trn("{0} way put in another place", "{0} ways put in another place", n, n));
                case TAGS -> parts.add(trn("{0} tag set", "{0} tags set", n, n));
                case OTHER_RELATIONS ->
                    parts.add(trn("{0} other relation changed", "{0} other relations changed", n, n));
                case SKIPPED -> parts.add(trn("{0} gap left open", "{0} gaps left open", n, n));
                default -> {
                }
            }
        }
        return String.join(", ", parts);
    }

    private static void showBubble(String text) {
        GuiHelper.runInEDT(() -> new Notification(text)
            .setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_LONG)
            .show());
    }
}
