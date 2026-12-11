package com.cargoshare;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.mongodb.MongoException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.cargoshare.ProviderListingController.Booking;
import com.cargoshare.ProviderListingController.BookingStatus;
import com.cargoshare.ProviderListingController.IssuedQuote;
import com.cargoshare.ProviderListingController.Listing;
import com.cargoshare.ProviderListingController.Status;

interface ListingRepository extends MongoRepository<Listing, UUID> {
    List<Listing> findAllByOrderByDepartureDateAscIdAsc();
    List<Listing> findByProviderIdOrderByDepartureDateAscIdAsc(UUID providerId);
    List<Listing> findByStatusInAndDepartureDateOrderByIdAsc(Collection<Status> status, LocalDate departureDate);
}

interface BookingRepository extends MongoRepository<Booking, UUID> {
    List<Booking> findAllByOrderByCreatedAtDescIdDesc();
    List<Booking> findByCustomerIdOrderByCreatedAtDescIdDesc(UUID customerId);
    List<Booking> findByProviderIdOrderByCreatedAtDescIdDesc(UUID providerId);
    boolean existsByAllocationContainerIdAndAllocationVoyageNumberAndListingIdNotAndStatusIn(
            String containerId, String voyageNumber, UUID listingId, Collection<BookingStatus> statuses);
    boolean existsByQuoteId(UUID quoteId);
    boolean existsByListingIdAndStatusIn(UUID listingId, Collection<BookingStatus> statuses);
}

interface QuoteRepository extends MongoRepository<IssuedQuote, UUID> {}

@Configuration(proxyBeanMethods = false)
class MongoStorage {
    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }

    @Bean
    MongoCustomConversions mongoCustomConversions() {
        return MongoCustomConversions.create(adapter -> adapter.useNativeDriverJavaTimeCodecs());
    }
}

@Component
class MongoWrites {
    private final TransactionTemplate transactions;

    MongoWrites(MongoDatabaseFactory factory) {
        var options = TransactionOptions.builder().readConcern(ReadConcern.SNAPSHOT)
                .readPreference(ReadPreference.primary()).writeConcern(WriteConcern.MAJORITY).build();
        transactions = new TransactionTemplate(new MongoTransactionManager(factory, options) {
            @Override
            protected void doCommit(MongoTransactionObject transaction) {
                for (int attempt = 0; ; attempt++) {
                    try {
                        transaction.commitTransaction();
                        return;
                    } catch (MongoException error) {
                        if (attempt == 3 || !error.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)) {
                            throw error;
                        }
                    }
                }
            }
        });
    }

    <T> T transaction(Supplier<T> operation) {
        for (int attempt = 0; ; attempt++) {
            try {
                return transactions.execute(status -> operation.get());
            } catch (RuntimeException error) {
                if (!retryable(error)) {
                    throw error;
                }
                if (attempt == 7) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                            "Concurrent changes could not be resolved. Refresh and retry.");
                }
            }
        }
    }

    private static boolean retryable(RuntimeException error) {
        if (error instanceof OptimisticLockingFailureException) {
            return true;
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof MongoException mongoError) {
                return !mongoError.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)
                        && mongoError.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL);
            }
        }
        return false;
    }

}
