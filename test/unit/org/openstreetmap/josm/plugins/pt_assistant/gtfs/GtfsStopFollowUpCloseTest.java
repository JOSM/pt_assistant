// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.gui.progress.swing.PleaseWaitProgressMonitor;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

@BasicPreferences
class GtfsStopFollowUpCloseTest {

    /** Counts the calls to {@link #close()}, the one that takes the dialog away. */
    private static final class Monitor extends PleaseWaitProgressMonitor {
        final CountDownLatch closed = new CountDownLatch(1);

        Monitor() {
            super((java.awt.Component) null);
        }

        @Override
        public void close() {
            closed.countDown();
        }
    }

    @Test
    void theDialogClosesOnceTheDownloadIsDone() throws InterruptedException {
        Monitor monitor = new Monitor();
        CompletableFuture<Void> download = new CompletableFuture<>();
        GtfsStopFollowUp.closeWhenDone(download, monitor);
        assertTrue(!monitor.closed.await(200, TimeUnit.MILLISECONDS), "closed while still downloading");

        download.complete(null);
        assertTrue(monitor.closed.await(10, TimeUnit.SECONDS), "dialog left open");
    }

    @Test
    void theDialogClosesWhenTheDownloadFails() throws InterruptedException {
        Monitor monitor = new Monitor();
        GtfsStopFollowUp.closeWhenDone(CompletableFuture.failedFuture(new IllegalStateException("offline")), monitor);
        assertTrue(monitor.closed.await(10, TimeUnit.SECONDS), "dialog left open");
    }
}
