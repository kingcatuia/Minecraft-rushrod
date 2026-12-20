package vn.uiacat.umcp.core.auth;

import java.io.IOException;
import java.util.Optional;

/** Durable storage for the credential snapshot. */
public interface CredentialStore {
    /** @return the stored snapshot, or empty if nothing has been stored yet. Throws if the data is unreadable. */
    Optional<CredentialSet> load() throws IOException;

    /** Durably replaces the stored snapshot. Must either fully succeed or leave the previous one intact. */
    void save(CredentialSet set) throws IOException;
}
