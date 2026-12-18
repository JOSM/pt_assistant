// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.spi.preferences.Config;

/** The network is asked for by painting (holding the read lock) and by fixes (not holding it): no deadlock. */
class PtNetworkLockOrderTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    @Test
    void aWriterInTheQueueDoesNotMakeTheTwoWaysOfAskingDeadlock() throws Exception {
        DataSet ds = new DataSet();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CountDownLatch painterHoldsReadLock = new CountDownLatch(1);
            CountDownLatch fixIsWaiting = new CountDownLatch(1);
            // the painter: holds the read lock, and asks for the network once the fix is waiting
            Future<?> painter = pool.submit(() -> {
                ds.getReadLock().lock();
                try {
                    painterHoldsReadLock.countDown();
                    fixIsWaiting.await();
                    PtNetwork.forDataSet(ds);
                } finally {
                    ds.getReadLock().unlock();
                }
                return null;
            });
            painterHoldsReadLock.await();
            // a writer queues up behind the painter's read lock, which makes new readers wait
            Future<?> writer = pool.submit(() -> {
                ds.beginUpdate();
                ds.endUpdate();
            });
            Thread.sleep(300);
            // a fix, on another thread, asks for the network without holding the read lock: it has to wait
            Future<PtNetwork> fix = pool.submit(() -> PtNetwork.forDataSet(ds));
            Thread.sleep(300);
            fixIsWaiting.countDown();
            // with the monitor held by the fix while it waits for the read lock, this would never finish
            painter.get(5, TimeUnit.SECONDS);
            writer.get(5, TimeUnit.SECONDS);
            assertNotNull(fix.get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
