package com.tomatolive.support.service;

public interface SupportAiClient {

    String generateAnswer(String question, SupportOrderContext context);
}
