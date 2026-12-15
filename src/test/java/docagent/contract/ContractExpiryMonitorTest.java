package docagent.contract;

import docagent.TestDocs;
import docagent.model.Status;
import docagent.persist.InMemoryPlatformStore;
import docagent.persist.StoreFixtures;
import docagent.persist.StoreModels.ContractRecord;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ContractExpiryMonitorTest {

    private static final LocalDate END = LocalDate.of(2027, 3, 31);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);

    @Test
    public void windowsAreThirtyFifteenSevenAndEnd() {
        assertEquals(Optional.empty(), ContractExpiryMonitor.windowFor(31));
        assertEquals(Optional.of(30), ContractExpiryMonitor.windowFor(30));
        assertEquals(Optional.of(30), ContractExpiryMonitor.windowFor(16));
        assertEquals(Optional.of(15), ContractExpiryMonitor.windowFor(15));
        assertEquals(Optional.of(15), ContractExpiryMonitor.windowFor(8));
        assertEquals(Optional.of(7), ContractExpiryMonitor.windowFor(7));
        assertEquals(Optional.of(7), ContractExpiryMonitor.windowFor(1));
        assertEquals(Optional.of(0), ContractExpiryMonitor.windowFor(0));
        assertEquals(Optional.of(0), ContractExpiryMonitor.windowFor(-40));
    }

    private static InMemoryPlatformStore storeWithContract() {
        InMemoryPlatformStore store = new InMemoryPlatformStore();
        ContractRecords.fromResult(StoreFixtures.contract("k1", LocalDate.of(2026, 1, 1), END, Status.APPROVED),
                Optional.of("Renews automatically for one year unless notice is given."), Instant.EPOCH)
                .ifPresent(store::saveContract);
        return store;
    }

    @Test
    public void eachWindowIsAnnouncedOnceAndNothingIsChangedOnTheContract() {
        InMemoryPlatformStore store = storeWithContract();
        List<ContractExpiryMonitor.Alert> seen = new ArrayList<>();
        ContractExpiryMonitor m = new ContractExpiryMonitor(store, CLOCK, seen::add);

        assertTrue(m.checkOn(END.minusDays(45)).isEmpty());               // too early
        assertEquals(30, m.checkOn(END.minusDays(29)).get(0).window());
        assertTrue("same window again", m.checkOn(END.minusDays(20)).isEmpty());
        assertEquals(15, m.checkOn(END.minusDays(10)).get(0).window());
        assertTrue(m.checkOn(END.minusDays(9)).isEmpty());
        // a monitor that was off for a while jumps straight to the current window
        assertEquals(0, m.checkOn(END.plusDays(3)).get(0).window());
        assertTrue(m.checkOn(END.plusDays(4)).isEmpty());

        assertEquals(3, seen.size());
        assertEquals(-3, seen.get(2).daysLeft());
        assertTrue(seen.get(2).describe().contains("ended 3 day(s) ago"));
        ContractRecord after = store.contracts().get(0);
        assertEquals(Optional.of(END), after.endDate());                  // never renewed or terminated
        assertEquals(Optional.of(0), after.lastWarningDays());
        assertEquals(Optional.of("Renews automatically for one year unless notice is given."), after.renewalClause());
    }

    @Test
    public void aFailingSinkDoesNotStopOtherContracts() {
        InMemoryPlatformStore store = storeWithContract();
        ContractRecords.fromResult(StoreFixtures.contract("k2", LocalDate.of(2026, 1, 1), END, Status.NEEDS_REVIEW),
                Optional.empty(), Instant.EPOCH).ifPresent(store::saveContract);
        ContractExpiryMonitor m = new ContractExpiryMonitor(store, CLOCK, a -> {
            throw new IllegalStateException("mail down");
        });
        assertEquals(2, m.checkOn(END.minusDays(5)).size());
    }

    @Test
    public void onlyUsableContractsAreMonitored() {
        Instant at = Instant.EPOCH;
        assertTrue(ContractRecords.fromResult(StoreFixtures.contract("r", LocalDate.of(2026, 1, 1), END, Status.REJECTED),
                Optional.empty(), at).isEmpty());
        assertTrue("ends before it starts", ContractRecords.fromResult(
                StoreFixtures.contract("x", END, LocalDate.of(2026, 1, 1), Status.NEEDS_REVIEW), Optional.empty(), at).isEmpty());
        assertTrue(ContractRecords.fromResult(StoreFixtures.invoice("i", "1", "A", "1", Status.APPROVED),
                Optional.empty(), at).isEmpty());
        ContractRecord c = ContractRecords.fromResult(
                StoreFixtures.contract("ok", LocalDate.of(2026, 1, 1), END, Status.APPROVED), Optional.empty(), at).orElseThrow();
        assertEquals(Optional.of("CTR-ok"), c.contractId());
        assertEquals(Optional.of(30), c.noticeDays());
        assertEquals(Optional.of("Northwind"), c.partyA());
    }

    @Test
    public void renewalClauseIsFoundInTheDocumentText() {
        assertEquals(Optional.of("This agreement renews automatically each year."),
                ContractRecords.renewalClause(TestDocs.doc("Contract ID: C-1\n  This agreement renews automatically each year.  ")));
        assertEquals(Optional.empty(), ContractRecords.renewalClause(TestDocs.doc("no such clause")));
    }

    @Test
    public void scheduledCheckRunsAndStops() throws InterruptedException {
        InMemoryPlatformStore store = new InMemoryPlatformStore();
        store.saveContract(new ContractRecord("soon", Optional.empty(), "s.txt", Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.of(LocalDate.now(Clock.systemUTC()).plusDays(3)), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Instant.EPOCH));
        java.util.concurrent.CountDownLatch fired = new java.util.concurrent.CountDownLatch(1);
        try (ContractExpiryMonitor m = new ContractExpiryMonitor(store, Clock.systemUTC(), a -> fired.countDown())) {
            m.start(java.time.Duration.ofHours(1), msg -> { });
            assertTrue(fired.await(5, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(Optional.of(7), store.contracts().get(0).lastWarningDays());
    }
}
