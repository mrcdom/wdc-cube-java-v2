package br.com.wdc.store.test.contract;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

import br.com.wdc.framework.domain.exception.BusinessException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.store.domain.StoreTransactions;

/**
 * What one sequence of operations produced on one side (local or through the REST API): a line per operation, then the
 * final state of the table. Two runs agree when their lines are equal.
 */
final class ContractRun {

    /**
     * Runs each operation of the local side the way the REST server runs a call: in a transaction of its own. Without
     * it, a failed write outside a transaction is compared with one the server rolled back.
     */
    static ContractRun local() {
        return new ContractRun(true);
    }

    static ContractRun rest() {
        return new ContractRun(false);
    }

    private final boolean inTransaction;

    private ContractRun(boolean inTransaction) {
        this.inTransaction = inTransaction;
    }

    final List<String> lines = new ArrayList<>();
    /** The full failure of each operation that failed, to explain a disagreement; not compared. */
    final List<String> failures = new ArrayList<>();

    void record(String operation, Supplier<String> outcome) {
        String line;
        try {
            line = operation + " -> " + (inTransaction
                    ? StoreTransactions.BEAN.get().requiredCall(tx -> outcome.get())
                    : outcome.get());
        } catch (RuntimeException caught) {
            line = operation + " -> fails: " + kindOf(caught);
            failures.add(operation + ": " + caught);
        }
        lines.add(line);
    }

    /**
     * The failures the contract names (the domain's exceptions, which the client maps back from the HTTP status) are
     * compared by kind; any other is unnamed, and {@link #assertAgree} refuses it on either side.
     */
    private static String kindOf(RuntimeException caught) {
        if (caught instanceof InvalidRequestException) {
            // a 400 through REST, whichever subclass the local side threw: the status is what crosses the wire
            return "InvalidRequestException";
        }
        // the plain BusinessException is what the client makes of a status it has no name for (a 500)
        return caught instanceof BusinessException && caught.getClass() != BusinessException.class
                ? caught.getClass().getSimpleName()
                : UNNAMED;
    }

    private static final String UNNAMED = "error";

    /**
     * Fails when a step of either side failed with no error of the contract, then when the two sides differ. A failure
     * the contract does not name is a failure of the repository, not of the request: a raw driver exception locally, a
     * 500 through REST. Both sides failing that way would still "agree".
     */
    static void assertAgree(ContractRun local, ContractRun rest) {
        assertNamedFailures("local", local);
        assertNamedFailures("REST", rest);
        int n = Math.max(local.lines.size(), rest.lines.size());
        for (int i = 0; i < n; i++) {
            var l = i < local.lines.size() ? local.lines.get(i) : "<nothing>";
            var r = i < rest.lines.size() ? rest.lines.get(i) : "<nothing>";
            if (!l.equals(r)) {
                throw new AssertionError("local and REST disagree at step " + i + ":\n  local: " + l + "\n  rest:  " + r
                        + "\nlocal failures: " + local.failures + "\nrest failures: " + rest.failures
                        + "\nsteps so far:\n  " + String.join("\n  ", local.lines.subList(0, Math.min(i + 1,
                                local.lines.size()))));
            }
        }
    }

    private static void assertNamedFailures(String side, ContractRun run) {
        for (int i = 0; i < run.lines.size(); i++) {
            if (run.lines.get(i).endsWith("-> fails: " + UNNAMED)) {
                throw new AssertionError(side + ", step " + i + " failed with no error of the contract:\n  "
                        + run.lines.get(i) + "\nfailures: " + run.failures + "\nsteps so far:\n  "
                        + String.join("\n  ", run.lines.subList(0, i + 1)));
            }
        }
    }

    // :: Rendering that shows every character

    static String text(String s) {
        if (s == null) {
            return "null";
        }
        var b = new StringBuilder("\"");
        s.chars().forEach(c -> {
            if (c >= 0x20 && c < 0x7f && c != '"' && c != '\\') {
                b.append((char) c);
            } else {
                b.append(String.format("\\u%04x", c));
            }
        });
        return b.append('"').toString();
    }

    static String bytes(byte[] b) {
        if (b == null) {
            return "null";
        }
        if (b.length <= 32) {
            return "0x" + HexFormat.of().formatHex(b);
        }
        return b.length + " bytes #" + Integer.toHexString(java.util.Arrays.hashCode(b));
    }
}
