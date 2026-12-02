package br.com.wdc.store.persistence.impl.security;

import static br.com.wdc.store.persistence.impl.scheme.Tables.EN_LOGIN_FAILURE;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;

import br.com.wdc.framework.domain.exception.ConstraintViolationException;
import br.com.wdc.framework.domain.exception.TooManyRequestsException;
import br.com.wdc.store.persistence.impl.StoreDSLContext;
import br.com.wdc.store.persistence.impl.repository.UserRepositoryImpl;

/**
 * Slows down password guessing on one account, whatever the way in (the REST API or a view whose presenters run on the
 * server). After {@code freeFailures} failed sign-ins in a row, each new attempt waits — {@code firstWait}, doubling
 * with each failure, up to {@code maxWait}; a success clears the count. A wait, not a lock: the user signs in once it
 * passes, and no one can lock an account out for good by failing on purpose. Failures older than {@code forgetAfter}
 * are forgotten.
 * <p>
 * Kept in the database ({@code EN_LOGIN_FAILURE}: the count and the last failure, in UTC), not in one instance's
 * memory: with several backend instances, attempts spread over them count as one. Each attempt is counted when it is
 * made, in one step with the check of the wait ({@link #attempt}), and a success clears the count. It complements the per-address limit of {@code /api/auth}, which can't tell a crowd of
 * addresses aiming at one account.
 */
public final class LoginThrottle {

	/** The width of {@code USERNAME}: a longer name is kept by its hash. */
	private static final int MAX_KEY = 100;

	/** Reads of the count an attempt makes at most, when other attempts keep counting before it. */
	private static final int MAX_ROUNDS = 8;

	private final int freeFailures;
	private final Duration firstWait;
	private final Duration maxWait;
	private final Duration forgetAfter;
	private final Clock clock;

	/** 5 free failures, then 30 s doubling up to 15 min; failures forgotten after 1 h. */
	public LoginThrottle() {
		this(5, Duration.ofSeconds(30), Duration.ofMinutes(15), Duration.ofHours(1), Clock.systemUTC());
	}

	public LoginThrottle(int freeFailures, Duration firstWait, Duration maxWait, Duration forgetAfter, Clock clock) {
		this.freeFailures = freeFailures;
		this.firstWait = firstWait;
		this.maxWait = maxWait;
		this.forgetAfter = forgetAfter;
		this.clock = clock;
	}

	/**
	 * An attempt to sign in as {@code userName}: refused while it must wait ({@link TooManyRequestsException} with the
	 * seconds left), counted as a failure otherwise — until it succeeds ({@link #succeeded}), which clears the count.
	 * The check and the count are one step: an {@code UPDATE} conditioned on the count and the instant read, so attempts
	 * that come together — on one instance or several — are counted one after the other, and those past the free ones
	 * wait, instead of all passing the check before any failure is counted.
	 */
	public void attempt(String userName) {
		var key = key(userName);
		for (int round = 0; round < MAX_ROUNDS; round++) {
			var row = dsl().select(EN_LOGIN_FAILURE.FAILURES, EN_LOGIN_FAILURE.LAST_FAILURE)
					.from(EN_LOGIN_FAILURE)
					.where(EN_LOGIN_FAILURE.USERNAME.eq(key))
					.fetchOne();
			var now = Instant.now(clock);
			if (row == null) {
				try {
					dsl().insertInto(EN_LOGIN_FAILURE)
							.set(EN_LOGIN_FAILURE.USERNAME, key)
							.set(EN_LOGIN_FAILURE.FAILURES, 1)
							.set(EN_LOGIN_FAILURE.LAST_FAILURE, utc(now))
							.execute();
					return;
				} catch (ConstraintViolationException countedByAnother) {
					continue; // another attempt counted first: read it again
				}
			}
			var last = row.value2().toInstant(ZoneOffset.UTC);
			var failures = last.plus(forgetAfter).isBefore(now) ? 0 : row.value1();
			var wait = waitAfter(failures);
			if (wait != null) {
				var left = Duration.between(now, last.plus(wait));
				if (!left.isNegative() && !left.isZero()) {
					throw new TooManyRequestsException("Too many failed sign-ins: try again later",
							(left.toMillis() + 999) / 1000);
				}
			}
			int counted = dsl().update(EN_LOGIN_FAILURE)
					.set(EN_LOGIN_FAILURE.FAILURES, failures + 1)
					.set(EN_LOGIN_FAILURE.LAST_FAILURE, utc(now))
					.where(EN_LOGIN_FAILURE.USERNAME.eq(key))
					.and(EN_LOGIN_FAILURE.FAILURES.eq(row.value1()))
					.and(EN_LOGIN_FAILURE.LAST_FAILURE.eq(row.value2()))
					.execute();
			if (counted == 1) {
				return;
			}
			// another attempt counted between the read and the update: read again, and wait if it is past the free ones
		}
		throw new TooManyRequestsException("Too many sign-ins at once: try again", 1L);
	}

	/** The attempt succeeded: the count starts over. */
	public void succeeded(String userName) {
		dsl().deleteFrom(EN_LOGIN_FAILURE)
				.where(EN_LOGIN_FAILURE.USERNAME.eq(key(userName)))
				.execute();
	}

	/** Drops the failures already forgotten. */
	public void evictExpired() {
		var cutoff = utc(Instant.now(clock).minus(forgetAfter));
		dsl().deleteFrom(EN_LOGIN_FAILURE)
				.where(EN_LOGIN_FAILURE.LAST_FAILURE.lt(cutoff))
				.execute();
	}

	/** The wait after {@code failures} in a row: {@code null} while they are free. */
	private Duration waitAfter(int failures) {
		int over = failures - freeFailures;
		if (over <= 0) {
			return null;
		}
		var wait = firstWait.multipliedBy(1L << Math.min(over - 1, 20));
		return wait.compareTo(maxWait) > 0 ? maxWait : wait;
	}

	private static DSLContext dsl() {
		return StoreDSLContext.BEAN.get();
	}

	private static LocalDateTime utc(Instant instant) {
		return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	/** How a user name is kept: as the login is unique ({@link UserRepositoryImpl#loginKey}), a longer one than the column by its SHA-256. */
	static String key(String userName) {
		var key = UserRepositoryImpl.loginKey(userName);
		if (key.length() <= MAX_KEY) {
			return key;
		}
		try {
			var digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
			return "#" + HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError("SHA-256 not available", e);
		}
	}
}
