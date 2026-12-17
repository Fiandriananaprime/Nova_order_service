package org.example.nova_order_service.grpc;

import com.novamarket.grpc.userdetails.BuyerDetails;
import com.novamarket.grpc.userdetails.BuyerDetailsServiceGrpc;
import com.novamarket.grpc.userdetails.GetUserDetailsRequest;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.List;

@Service
public class BuyerDetailsGrpcService extends BuyerDetailsServiceGrpc.BuyerDetailsServiceImplBase {
    private final JdbcTemplate jdbcTemplate;

    public BuyerDetailsGrpcService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void getBuyerDetails(
            GetUserDetailsRequest request,
            StreamObserver<BuyerDetails> responseObserver
    ) {
        try {
            UUID buyerId = UUID.fromString(request.getUserId());
            BuyerStats stats = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)::int AS order_count,
                           COALESCE(SUM(total), 0)::double precision AS total_spent
                    FROM orders
                    WHERE buyer_id = ?
                    """,
                    (resultSet, rowNumber) -> new BuyerStats(
                            resultSet.getInt("order_count"),
                            resultSet.getDouble("total_spent")
                    ),
                    buyerId
            );

            if (stats == null) {
                stats = new BuyerStats(0, 0);
            }

            responseObserver.onNext(BuyerDetails.newBuilder()
                    .setOrderCount(stats.orderCount())
                    .setTotalSpent(stats.totalSpent())
                    .addAllPreferedCategories(List.of())
                    .build());
            responseObserver.onCompleted();
        } catch (IllegalArgumentException error) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("user_id must be a UUID.")
                    .asRuntimeException());
        } catch (RuntimeException error) {
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Unable to retrieve buyer details.")
                    .withCause(error)
                    .asRuntimeException());
        }
    }

    private record BuyerStats(int orderCount, double totalSpent) {}
}
