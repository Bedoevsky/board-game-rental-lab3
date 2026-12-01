package ru.boardrental.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

public final class Subscription {
    private static final Logger log = LoggerFactory.getLogger(Subscription.class);
    private final RentalEvents.Broker broker;
    private final String deadLetterTopic;
    private long failedOffset = -1;
    private int attempts;

    public Subscription(RentalEvents.Broker broker, String deadLetterTopic) {
        this.broker = broker;
        this.deadLetterTopic = deadLetterTopic;
    }

    public void poll(LongSupplier offset, Consumer<RentalEvents.Message> consume, LongConsumer skip) {
        try {
            var message = broker.next(offset.getAsLong());
            if (message == null) {
                return;
            }
            try {
                consume.accept(message);
                attempts = 0;
            } catch (IllegalArgumentException | ApiProblem failure) {
                if (failedOffset != message.offset()) {
                    failedOffset = message.offset();
                    attempts = 0;
                }
                attempts++;
                log.warn("Could not consume event {} at offset {} (attempt {})",
                        message.event().eventId(), message.offset(), attempts, failure);
                if (attempts >= 3) {
                    broker.publish(deadLetterTopic, message.key(), message.event());
                    skip.accept(message.offset());
                }
            }
        } catch (ServiceHttp.Unavailable failure) {
            log.debug("Broker temporarily unavailable", failure);
        }
    }

    public static final class Inbox {
        public long offset;
        public Set<UUID> received = new HashSet<>();

        public void consume(RentalEvents.Message message, Runnable apply) {
            if (received.add(message.event().eventId())) {
                apply.run();
            }
            offset = message.offset();
        }
    }
}
