package com.baramej.fawtara.controller;

import com.baramej.fawtara.peppol.ParticipantLookupService;
import com.baramej.fawtara.pipeline.TransientFailureException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@RestController
@RequestMapping("/api/v1/participants")
@RequiredArgsConstructor
public class ParticipantController {

    private final ParticipantLookupService lookup;

    /** GET /api/v1/participants/OM1100005523  or  /api/v1/participants/0088:5790000435951 */
    @GetMapping("/{id}")
    public Map<String, Object> check(@PathVariable String id) {
        return result(normalise(id));
    }

    /** POST /api/v1/participants/check  body: ["OM1100005523", "OM1100009999"]  (max 100) */
    @PostMapping("/check")
    public List<Map<String, Object>> checkMany(@RequestBody List<String> ids) {
        if (ids == null || ids.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "1–100 identifiers per call");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : ids) out.add(result(normalise(id)));
        return out;
    }

    private Map<String, Object> result(String pid) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("participantId", pid);
        try {
            m.put("registered", lookup.lookup(pid) == ParticipantLookupService.Result.REGISTERED);
        } catch (TransientFailureException e) {
            m.put("registered", null);
            m.put("error", "Lookup temporarily unavailable");
        }
        return m;
    }

    private static String normalise(String id) {
        String v = id == null ? "" : id.trim();
        if (v.matches("^OM\\d{10}$")) return "0248:" + v;
        if (v.matches("^\\d{4}:.+$")) return v;
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Use an Oman VATIN (OM + 10 digits) or scheme:value");
    }
}