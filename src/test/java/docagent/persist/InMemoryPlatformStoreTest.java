package docagent.persist;

/** Runs the store contract against the in-memory implementation. */
public class InMemoryPlatformStoreTest extends PlatformStoreContract {

    @Override
    protected PlatformStore store() {
        return new InMemoryPlatformStore();
    }
}
