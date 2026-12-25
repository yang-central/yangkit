package org.yangcentral.yangkit.xpath.impl.function;

import org.jaxen.FunctionCallException;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EnumValueFunctionTest {
    private final EnumValueFunction function = new EnumValueFunction();

    @Test
    void emptyNodeSetReturnsNumericNaN() throws Exception {
        assertEquals(Double.NaN, function.call(null, Collections.singletonList(Collections.emptyList())));
    }

    @Test
    void missingArgumentIsNotAnEmptyNodeSet() {
        assertThrows(FunctionCallException.class, () -> function.call(null, Collections.emptyList()));
    }
}
