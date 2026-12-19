package com.cinx.reporting.reporting.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.utils.BusinessTime;
import com.cinx.reporting.reporting.application.query.AdminDashboard;
import com.cinx.reporting.reporting.application.query.AdminDashboard.CourseRank;
import com.cinx.reporting.reporting.application.query.AdminDashboard.EnrollmentPoint;
import com.cinx.reporting.reporting.application.query.AdminDashboard.RevenuePoint;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjectionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The admin dashboard's revenue, order and enrollment figures for a range of business days, read from the
 * projections of the other services' events. Times are stored in UTC and bucketed in the business time zone.
 */
@Service
@RequiredArgsConstructor
public class AdminDashboardService {
    static final int MAX_DAYS = 366;
    static final int TOP = 5;

    private final OrderProjectionRepository orders;
    private final OrderLineProjectionRepository lines;
    private final EnrollmentProjectionRepository enrollments;
    private final CourseTitleProjectionRepository titles;

    @Transactional(readOnly = true)
    public AdminDashboard dashboard(LocalDate start, LocalDate end, boolean byMonth) {
        if (start == null || end == null || end.isBefore(start) || start.plusDays(MAX_DAYS).isBefore(end)) {
            throw new BadRequestException("startDate and endDate must be a range of at most " + MAX_DAYS + " days");
        }
        LocalDateTime from = utc(start);
        LocalDateTime to = utc(end.plusDays(1));

        List<OrderProjection> placed = orders.findByPlacedAtGreaterThanEqualAndPlacedAtLessThan(from, to);
        List<OrderProjection> paid = orders.findByStatusAndPaidAtGreaterThanEqualAndPaidAtLessThan("PAID", from, to);
        List<EnrollmentProjection> granted = enrollments.findByGrantedAtGreaterThanEqualAndGrantedAtLessThan(from, to);
        Map<String, List<OrderLineProjection>> linesByOrder = paid.isEmpty() ? Map.of()
                : lines.findByOrderIdIn(paid.stream().map(OrderProjection::getOrderId).toList()).stream()
                        .collect(Collectors.groupingBy(OrderLineProjection::getOrderId));

        return new AdminDashboard(
                sum(paid, OrderProjectionAmounts::gross),
                sum(paid, o -> o.getPlatformFee() == null ? BigDecimal.ZERO : o.getPlatformFee()),
                placed.size(),
                paid.size(),
                paid.stream().map(OrderProjection::getUserId).filter(Objects::nonNull).distinct().count(),
                granted.size(),
                revenueSeries(paid, start, end, byMonth),
                enrollmentSeries(granted, start, end, byMonth),
                topByRevenue(paid, linesByOrder),
                topByEnrollments(granted));
    }

    private List<RevenuePoint> revenueSeries(List<OrderProjection> paid, LocalDate start, LocalDate end, boolean byMonth) {
        Map<String, BigDecimal[]> buckets = new TreeMap<>();
        labels(start, end, byMonth).forEach(label -> buckets.put(label, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO}));
        for (OrderProjection order : paid) {
            BigDecimal[] bucket = buckets.get(label(order.getPaidAt(), byMonth));
            if (bucket == null) continue;
            bucket[0] = bucket[0].add(OrderProjectionAmounts.gross(order));
            bucket[1] = bucket[1].add(order.getPlatformFee() == null ? BigDecimal.ZERO : order.getPlatformFee());
        }
        return buckets.entrySet().stream().map(e -> new RevenuePoint(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
    }

    private List<EnrollmentPoint> enrollmentSeries(List<EnrollmentProjection> granted, LocalDate start, LocalDate end, boolean byMonth) {
        Map<String, Long> buckets = new TreeMap<>();
        labels(start, end, byMonth).forEach(label -> buckets.put(label, 0L));
        granted.forEach(e -> buckets.computeIfPresent(label(e.getGrantedAt(), byMonth), (k, v) -> v + 1));
        return buckets.entrySet().stream().map(e -> new EnrollmentPoint(e.getKey(), e.getValue())).toList();
    }

    private List<CourseRank> topByRevenue(List<OrderProjection> paid, Map<String, List<OrderLineProjection>> linesByOrder) {
        Map<String, BigDecimal> revenue = new HashMap<>();
        Map<String, String> lineTitles = new HashMap<>();
        for (OrderProjection order : paid) {
            for (OrderLineProjection line : linesByOrder.getOrDefault(order.getOrderId(), List.of())) {
                revenue.merge(line.getCourseId(), line.getAllocatedAmount(), BigDecimal::add);
                lineTitles.put(line.getCourseId(), line.getTitle());
            }
        }
        Map<String, String> known = titlesOf(revenue.keySet());
        return revenue.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .limit(TOP)
                .map(e -> new CourseRank(e.getKey(), known.getOrDefault(e.getKey(), lineTitles.get(e.getKey())), e.getValue(), 0))
                .toList();
    }

    private List<CourseRank> topByEnrollments(List<EnrollmentProjection> granted) {
        Map<String, Long> counts = granted.stream().collect(Collectors.groupingBy(EnrollmentProjection::getCourseId, Collectors.counting()));
        Map<String, String> known = titlesOf(counts.keySet());
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(TOP)
                .map(e -> new CourseRank(e.getKey(), known.get(e.getKey()), BigDecimal.ZERO, e.getValue()))
                .toList();
    }

    /** The latest title of each course; a course reporting has not heard about yet is named by an order line that sold it. */
    private Map<String, String> titlesOf(Set<String> courseIds) {
        if (courseIds.isEmpty()) return Map.of();
        Map<String, String> known = new HashMap<>();
        lines.findByCourseIdIn(courseIds).forEach(line -> {
            if (line.getTitle() != null) known.put(line.getCourseId(), line.getTitle());
        });
        titles.findAllById(new HashSet<>(courseIds)).forEach(t -> known.put(t.getCourseId(), t.getTitle()));
        return known;
    }

    private static BigDecimal sum(List<OrderProjection> list, Function<OrderProjection, BigDecimal> amount) {
        return list.stream().map(amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static LocalDateTime utc(LocalDate businessDay) {
        return LocalDateTime.ofInstant(BusinessTime.startOf(businessDay), ZoneOffset.UTC);
    }

    private static String label(LocalDateTime utcTime, boolean byMonth) {
        LocalDate day = BusinessTime.dayOf(utcTime.toInstant(ZoneOffset.UTC));
        return byMonth ? YearMonth.from(day).toString() : day.toString();
    }

    private static List<String> labels(LocalDate start, LocalDate end, boolean byMonth) {
        List<String> labels = new ArrayList<>();
        if (byMonth) {
            for (YearMonth m = YearMonth.from(start); !m.isAfter(YearMonth.from(end)); m = m.plusMonths(1)) labels.add(m.toString());
        } else {
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) labels.add(d.toString());
        }
        return labels;
    }

    /** What an order brought in before the platform's share: list price minus the voucher. */
    private static final class OrderProjectionAmounts {
        static BigDecimal gross(OrderProjection order) {
            BigDecimal price = order.getTotalPrice() == null ? BigDecimal.ZERO : order.getTotalPrice();
            BigDecimal discount = order.getDiscounted() == null ? BigDecimal.ZERO : order.getDiscounted();
            return price.subtract(discount);
        }
    }
}
