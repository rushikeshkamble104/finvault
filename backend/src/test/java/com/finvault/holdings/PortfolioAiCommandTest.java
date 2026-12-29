package com.finvault.holdings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import com.finvault.security.SecurityAuditService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PortfolioAiCommandTest {

    private static HoldingEntity holding(long id, long userId, String type, String inst, String name, String cur, String inv, String rate) {
        HoldingEntity h = new HoldingEntity();
        ReflectionTestUtils.setField(h, "id", id);
        h.setUserId(userId);
        h.setAssetType(type);
        h.setInstitution(inst);
        h.setName(name);
        h.setCurrentValue(new BigDecimal(cur));
        h.setInvestedValue(new BigDecimal(inv));
        if (rate != null) h.setInterestRate(new BigDecimal(rate));
        return h;
    }

    private List<HoldingEntity> sampleHoldings() {
        return List.of(
                holding(3L, 1L, "BANK", "SBI", "SBI Savings XXXXXXX7807", "559.00", "559.00", null),
                holding(4L, 1L, "BANK", "ICICI Bank", "ICICI Savings XXXXXXXX3805", "38846.16", "38846.16", null),
                holding(6L, 1L, "BANK", "IDFC FIRST Bank", "Savings Account", "30007.00", "30007.00", null),
                holding(7L, 1L, "FD", "IDFC FIRST Bank", "Fixed Deposit (Consolidated)", "50000.00", "50000.00", null),
                holding(8L, 1L, "BANK", "Bank of Maharashtra", "Savings Account XXXX4451", "4875.14", "4875.14", null)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void parsesExactUserCompoundCommandAndAppliesWithUndo() {
        HoldingRepository repo = mock(HoldingRepository.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        SecurityAuditService audit = mock(SecurityAuditService.class);

        List<HoldingEntity> list = sampleHoldings();
        when(repo.findByUserIdOrderByAssetTypeAscCurrentValueDesc(1L)).thenReturn(list);
        when(repo.findById(6L)).thenReturn(Optional.of(list.get(2)));
        when(repo.findById(7L)).thenReturn(Optional.of(list.get(3)));
        when(repo.save(any(HoldingEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        PortfolioAiCommandService svc = new PortfolioAiCommandService(repo, ollama, audit, new ObjectMapper());
        Map<String, Object> res = svc.executeCommand(
                1L,
                "update bank balance of IDFC bank to 80000 and target to 500000 and FD interest set to IDFC 50000 FD to 7%",
                false,
                null,
                "owner@example.com",
                "WEB"
        );

        assertThat(res.get("applied")).isEqualTo(true);
        assertThat(res.get("engine")).isEqualTo("fast-rules");
        verify(ollama, never()).listInstalledModels(); // Zero LLM tokens spent!

        List<Map<String, Object>> changes = (List<Map<String, Object>>) res.get("changes");
        assertThat(changes).hasSize(2);
        assertThat(list.get(2).getCurrentValue()).isEqualByComparingTo("80000.00");
        assertThat(list.get(2).getInvestedValue()).isEqualByComparingTo("500000.00");
        assertThat(list.get(3).getInterestRate()).isEqualByComparingTo("7.00");
        assertThat(list.get(3).getCurrentValue()).isEqualByComparingTo("50000.00"); // untouched!

        String token = String.valueOf(res.get("undoToken"));
        Map<String, Object> undoRes = svc.undo(1L, token, "owner@example.com", "WEB");
        assertThat(undoRes.get("undone")).isEqualTo(true);
        assertThat(list.get(2).getCurrentValue()).isEqualByComparingTo("30007.00");
        assertThat(list.get(2).getInvestedValue()).isEqualByComparingTo("30007.00");
        assertThat(list.get(3).getInterestRate()).isNull();
    }

    @Test
    void handlesReorderedWordsIndianUnitsAndDates() {
        HoldingRepository repo = mock(HoldingRepository.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        SecurityAuditService audit = mock(SecurityAuditService.class);
        List<HoldingEntity> list = sampleHoldings();
        when(repo.findByUserIdOrderByAssetTypeAscCurrentValueDesc(1L)).thenReturn(list);

        PortfolioAiCommandService svc = new PortfolioAiCommandService(repo, ollama, audit, new ObjectMapper());

        var p1 = svc.parseDeterministic("set 7.25% rate on my 50k idfc fd, maturity 15 Aug 2027", list, null);
        assertThat(p1.opsByHolding).containsKey(7L);
        assertThat(p1.opsByHolding.get(7L).interestRate).isEqualByComparingTo("7.25");
        assertThat(p1.opsByHolding.get(7L).maturityDate).isEqualTo(LocalDate.of(2027, 8, 15));

        var p2 = svc.parseDeterministic("make bom balance 12,500 target 1L", list, null);
        assertThat(p2.opsByHolding).containsKey(8L);
        assertThat(p2.opsByHolding.get(8L).currentValue).isEqualByComparingTo("12500.00");
        assertThat(p2.opsByHolding.get(8L).investedValue).isEqualByComparingTo("100000.00");

        var p3 = svc.parseDeterministic("idfc savings 80k, basis 5 lakh", list, null);
        assertThat(p3.opsByHolding).containsKey(6L);
        assertThat(p3.opsByHolding.get(6L).currentValue).isEqualByComparingTo("80000.00");
        assertThat(p3.opsByHolding.get(6L).investedValue).isEqualByComparingTo("500000.00");
    }

    @Test
    void detectsAmbiguousMatchesWithoutMutatingWrongRow() {
        HoldingRepository repo = mock(HoldingRepository.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        SecurityAuditService audit = mock(SecurityAuditService.class);
        List<HoldingEntity> list = List.of(
                holding(10L, 1L, "FD", "IDFC FIRST Bank", "FD A", "50000.00", "50000.00", null),
                holding(11L, 1L, "FD", "IDFC FIRST Bank", "FD B", "75000.00", "75000.00", null)
        );
        when(repo.findByUserIdOrderByAssetTypeAscCurrentValueDesc(1L)).thenReturn(list);

        PortfolioAiCommandService svc = new PortfolioAiCommandService(repo, ollama, audit, new ObjectMapper());
        Map<String, Object> res = svc.executeCommand(1L, "set idfc fd rate to 7%", false, null, "u", "WEB");

        assertThat(res.get("applied")).isEqualTo(false);
        assertThat((List<?>) res.get("ambiguous")).hasSize(1);
        verify(repo, never()).save(any());
    }
}
