package trip.domain;

import org.junit.jupiter.api.Test;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingDecision;
import trip.domain.booking.BookingQuote;
import trip.domain.conversation.ChatSession;
import trip.domain.memory.MemoryFact;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityEncapsulationTest {
    @Test
    void entitiesAndFrozenQuotesKeepStatePrivateAndExposeNoSetters() {
        /*
         * 检查编译后的方法，覆盖 Lombok 自动生成的访问器。
         */
        for (Class<?> model : Arrays.asList(ChatSession.class, MemoryFact.class, Trip.class, Booking.class,
                BookingQuote.class)) {
            assertTrue(Modifier.isFinal(model.getModifiers()), model::getName);
            for (Field field : model.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers)) continue;
                assertTrue(Modifier.isPrivate(modifiers) && Modifier.isFinal(modifiers), field::toString);
            }
            for (Method method : model.getDeclaredMethods()) {
                assertFalse(method.getName().matches("set[A-Z].*"), method::toString);
            }
        }
    }

    @Test
    void javaBeansExposeReadOnlyPropertiesIncludingNullableBooleans() throws IntrospectionException {
        assertReadOnly(Trip.class, "destination", "getDestination");
        assertReadOnly(ChatSession.class, "messages", "getMessages");
        assertReadOnly(BookingQuote.class, "quoteId", "getQuoteId");
        assertReadOnly(BookingDecision.class, "approved", "isApproved");
        assertReadOnly(TripChanges.class, "budget", "getBudget");
        assertReadOnly(MemoryFact.class, "active", "isActive");
    }

    private static void assertReadOnly(Class<?> type, String property, String getter) throws IntrospectionException {
        PropertyDescriptor descriptor = Arrays.stream(Introspector.getBeanInfo(type, Object.class).getPropertyDescriptors())
                .filter(candidate -> property.equals(candidate.getName()))
                .findFirst().orElseThrow(() -> new AssertionError(type.getName() + "." + property));
        assertEquals(getter, descriptor.getReadMethod().getName());
        assertNull(descriptor.getWriteMethod());
        assertThrows(NoSuchMethodException.class, () -> type.getMethod(property));
    }
}
