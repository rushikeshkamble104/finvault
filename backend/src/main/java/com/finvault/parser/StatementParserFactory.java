package com.finvault.parser;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
public class StatementParserFactory {

    private final List<StatementParserStrategy> strategies;

    public StatementParserFactory(List<StatementParserStrategy> strategies) {
        this.strategies = strategies;
    }

    public Optional<StatementParserStrategy> resolve(String bankCode, String productType) {
        return strategies.stream()
                .filter(s -> s.supports(bankCode, productType))
                .findFirst();
    }
}
