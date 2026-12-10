package com.currencyanalyzer.ai.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiAssistantPropertiesTests {

    @Test
    void clampsTemperatureIntoTheClosedRangeThroughTwo() {
        AiAssistantProperties props = new AiAssistantProperties();
        assertEquals(0.2, props.getTemperature(), 0.0);
        assertEquals(0.0, props.getQuoteTemperature(), 0.0);

        props.setTemperature(0);
        props.setQuoteTemperature(0);
        assertEquals(0.0, props.getTemperature(), 0.0);
        assertEquals(0.0, props.getQuoteTemperature(), 0.0);

        props.setTemperature(-0.4);
        props.setQuoteTemperature(-1);
        assertEquals(0.0, props.getTemperature(), 0.0);
        assertEquals(0.0, props.getQuoteTemperature(), 0.0);

        props.setTemperature(2.5);
        props.setQuoteTemperature(3);
        assertEquals(2.0, props.getTemperature(), 0.0);
        assertEquals(2.0, props.getQuoteTemperature(), 0.0);

        props.setTemperature(2.0);
        props.setQuoteTemperature(0.2);
        assertEquals(2.0, props.getTemperature(), 0.0);
        assertEquals(0.2, props.getQuoteTemperature(), 0.0);

        props.setTemperature(Double.NaN);
        props.setQuoteTemperature(Double.POSITIVE_INFINITY);
        assertEquals(0.0, props.getTemperature(), 0.0);
        assertEquals(2.0, props.getQuoteTemperature(), 0.0);
    }
}
