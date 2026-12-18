package com.finvault.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final FinanceAgentService agentService;

    public AgentController(FinanceAgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/ask")
    public Map<String, Object> ask(@Valid @RequestBody AskRequest req) {
        return agentService.ask(req.question());
    }

    public record AskRequest(@NotBlank String question) {
    }
}
