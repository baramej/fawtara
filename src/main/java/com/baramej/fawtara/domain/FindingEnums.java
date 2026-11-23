package com.baramej.fawtara.domain;

public final class FindingEnums {
    private FindingEnums() {}

    public enum Source   { BUSINESS, PINT, TDD, MLS_C3, MLS_C5, AS4, SYSTEM }
    public enum Severity { ERROR, WARNING, INFO }
}