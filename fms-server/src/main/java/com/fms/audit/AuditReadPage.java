package com.fms.audit;

import com.fms.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.PriorityQueue;
import java.util.function.Function;
import org.springframework.http.HttpStatus;

/** 多个已鉴权来源按同一全序合并，在线使用键集翻页，只保留请求页及各来源当前一批。 */
final class AuditReadPage {
    private static final int ONLINE_BATCH_SIZE = 200;
    private static final Comparator<AuditEvent> ORDER = Comparator.comparing(AuditEvent::occurredAtIso).reversed()
        .thenComparing(e -> location(e).source())
        .thenComparing(e -> location(e).owner())
        .thenComparing(Comparator.comparingLong(AuditEvent::eventId).reversed());
    private final List<Iterator<AuditEvent>> sources = new ArrayList<>();
    private final AuditLogView.PageRequest page;
    private long total;

    AuditReadPage(AuditLogView.PageRequest page) { this.page=page; }

    void archived(List<AuditEvent> events) {
        if (events == null) throw unavailable();
        events.forEach(AuditReadPage::location);
        sources.add(events.stream().sorted(ORDER).iterator());
    }

    void online(TenantAuditEventQueryMapper.Criteria criteria, Function<TenantAuditEventQueryMapper.Criteria,List<AuditEvent>> load,
        Function<List<AuditEvent>,List<AuditEvent>> project) {
        sources.add(new Iterator<>() {
            private Iterator<AuditEvent> batch = List.<AuditEvent>of().iterator();
            private AuditEvent last;
            private AuditEventReference.Location scope;
            private boolean done;
            public boolean hasNext() {
                while (!batch.hasNext() && !done) {
                    var rows = load.apply(criteria.pageAfter(last));
                    if (rows == null || rows.size() > ONLINE_BATCH_SIZE) throw unavailable();
                    done = rows.size() < ONLINE_BATCH_SIZE;
                    if (rows.isEmpty()) break;
                    var pageIdentities = new HashSet<String>();
                    for (var row : rows) {
                        var current = location(row);
                        if (scope == null) scope = current;
                        if (scope.source() != current.source() || !scope.owner().equals(current.owner())
                            || !pageIdentities.add(row.eventRef()) || last != null && ORDER.compare(last, row) >= 0)
                            throw unavailable();
                        last = row;
                    }
                    var visible = project.apply(rows);
                    requireOrderedSubset(rows, visible);
                    batch = visible.iterator();
                }
                return batch.hasNext();
            }
            public AuditEvent next() {
                if (!hasNext()) throw new NoSuchElementException();
                return batch.next();
            }
        });
    }

    private static AuditEventReference.Location location(AuditEvent event) {
        if (event == null || event.occurredAtIso() == null) throw unavailable();
        try {
            var location = AuditEventReference.parse(event.eventRef());
            if (location.eventId() != event.eventId()) throw unavailable();
            return location;
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static void requireOrderedSubset(List<AuditEvent> rows, List<AuditEvent> visible) {
        if (visible == null) throw unavailable();
        int offset = 0;
        for (var event : visible) {
            if (event == null) throw unavailable();
            while (offset < rows.size() && !rows.get(offset).eventRef().equals(event.eventRef())) offset++;
            if (offset == rows.size()) throw unavailable();
            var original = rows.get(offset);
            if (original.eventId() != event.eventId() || !original.occurredAtIso().equals(event.occurredAtIso())) throw unavailable();
            offset++;
        }
    }

    List<AuditEvent> collect() {
        record Cursor(AuditEvent event,Iterator<AuditEvent> source) { }
        var heap = new PriorityQueue<Cursor>(Comparator.comparing(Cursor::event,ORDER));
        for (var source : sources) if (source.hasNext()) heap.add(new Cursor(source.next(),source));
        var records = new ArrayList<AuditEvent>();
        long start = page == null ? 0 : ((long)page.page()-1) * page.pageSize();
        long limit = page == null ? Long.MAX_VALUE : start + page.pageSize();
        while (!heap.isEmpty()) {
            var cursor = heap.remove();
            AuditEvent event = cursor.event();
            if (cursor.source().hasNext()) heap.add(new Cursor(cursor.source().next(),cursor.source()));
            while (!heap.isEmpty() && event.eventRef().equals(heap.element().event().eventRef())) {
                var replica = heap.remove();
                boolean archived = event.readFacts() != null && event.readFacts().archiveBatchId() != null;
                boolean otherArchived = replica.event().readFacts() != null && replica.event().readFacts().archiveBatchId() != null;
                if (archived == otherArchived) throw unavailable();
                // 确认归档回读已核同ID在线副本全部原列；保留已知归档批次。
                if (otherArchived) event = replica.event();
                if (replica.source().hasNext()) heap.add(new Cursor(replica.source().next(),replica.source()));
            }
            if (total >= start && total < limit) records.add(event);
            total = Math.incrementExact(total);
        }
        return records;
    }

    AuditLogView.Page response(List<AuditEvent> events, boolean ipVisible, boolean platform) {
        return new AuditLogView.Page(events.stream().map(e -> AuditLogView.row(e,false,ipVisible,platform)).toList(),
            Long.toString(total),page.page(),page.pageSize(),true,ipVisible);
    }

    private static BusinessException unavailable() {
        return new BusinessException(90150006,"审计事件次序或身份不一致",HttpStatus.CONFLICT);
    }
}
