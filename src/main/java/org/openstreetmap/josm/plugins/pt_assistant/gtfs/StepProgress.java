// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

/**
 * Reports the progress of a task in two levels: the step it is in, and how far that step is. May be called from any
 * thread.
 */
public interface StepProgress {

    /** Reports nothing. */
    StepProgress NONE = new StepProgress() {
        @Override
        public void step(int index, int count, String label) {
            // nothing
        }

        @Override
        public void detail(String text, int done, int total) {
            // nothing
        }
    };

    /**
     * A new step begins.
     *
     * @param index the step, counted from 1
     * @param count the number of steps
     * @param label what the step does
     */
    void step(int index, int count, String label);

    /**
     * Progress within the current step.
     *
     * @param text what is being done
     * @param done how much of it is done
     * @param total how much there is in all, or 0 or less if that is not known
     */
    void detail(String text, int done, int total);
}
