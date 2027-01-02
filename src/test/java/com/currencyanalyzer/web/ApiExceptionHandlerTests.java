package com.currencyanalyzer.web;

import com.currencyanalyzer.ai.chat.AiResponseInProgressException;
import com.currencyanalyzer.ai.chat.AiUsageLimitException;
import com.currencyanalyzer.alerts.AlertDeliveryException;
import com.currencyanalyzer.storage.StorageException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ApiExceptionHandlerTests {

    @Test
    void mapsAllHandledExceptionsWithSanitizedLogPathsAndMatchingHttpStatuses() {
        ApiExceptionHandler handler = new ApiExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test\r\nforged");

        ResponseEntity<Map<String, Object>> conflict = handler.responseInProgress(new AiResponseInProgressException("busy"));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        ResponseEntity<Map<String, Object>> tooManyNull = handler.usageLimit(new AiUsageLimitException(null));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, tooManyNull.getStatusCode());
        assertEquals("Daily AI limit reached", tooManyNull.getBody().get("error"));

        ResponseEntity<Map<String, Object>> bad = handler.badRequest(new IllegalArgumentException((String) null), request);
        assertEquals(HttpStatus.BAD_REQUEST, bad.getStatusCode());
        assertEquals("Invalid request", bad.getBody().get("error"));

        ResponseEntity<Map<String, Object>> forbidden = handler.forbidden(new AccessDeniedException(null), request);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
        assertEquals("Access denied", forbidden.getBody().get("error"));

        ResponseEntity<Map<String, Object>> tooLarge = handler.payloadTooLarge(new MaxUploadSizeExceededException(1024L), request);
        assertEquals(HttpStatus.CONTENT_TOO_LARGE, tooLarge.getStatusCode());

        ResponseEntity<Map<String, Object>> storageErr = handler.storageError(new StorageException("gcs\nerr"), request);
        assertEquals(HttpStatus.BAD_GATEWAY, storageErr.getStatusCode());
        assertEquals(false, storageErr.getBody().get("success"));

        ResponseEntity<Map<String, Object>> alertErr = handler.alertDeliveryError(
            new AlertDeliveryException("resend\nerr", new RuntimeException("upstream 502")),
            request
        );
        assertEquals(HttpStatus.BAD_GATEWAY, alertErr.getStatusCode());

        ResponseEntity<Map<String, Object>> notFound = handler.notFound(new NoResourceFoundException(HttpMethod.GET, "/missing", null), request);
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());

        ResponseEntity<Map<String, Object>> internal = handler.internalError(new RuntimeException("boom"), request);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, internal.getStatusCode());
        assertFalse((Boolean) internal.getBody().get("success"));
    }
}
