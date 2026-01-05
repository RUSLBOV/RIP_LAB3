package com.example.newsservice.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.example.newsservice.model.NewsArticle;
import com.example.newsservice.model.ScoringResponse;

import reactor.core.publisher.Mono;

@Service
public class NewsScoringService {

    private static final Logger log = LoggerFactory.getLogger(NewsScoringService.class);

    //  Кэширование скомпилированных regex
    private static final Pattern NON_ALPHANUM = Pattern.compile("[^a-zA-Z0-9\\s]");
    private static final Pattern MULTIPLE_SPACES = Pattern.compile("\\s+");

    private static final List<String> TEMPLATES = Arrays.asList(
        "Breaking: %s festival announced in Berlin with over 50 performers",
        "How %s changed my life — a personal story of transformation",
        "Olympic committee debates inclusion of %s as demonstration sport"
    );

    private static final List<String> CONTENT_FRAGMENTS = Arrays.asList(
        "The event will take place this summer. Tickets go on sale next week.",
        "The sound design pushes boundaries of traditional expectations."
    );

    //  Предварительная генерация статей (если допустимо по ТЗ)
    // private static final List<NewsArticle> CACHED_ARTICLES = generateFakeArticles(50_000);

    public Mono<ScoringResponse> scoreArticles(String topic) {
        // Шаг 1: Генерация (можно заменить на кэш, если допустимо)
        List<NewsArticle> articles = generateFakeArticles(50_000);

        long startTime = System.currentTimeMillis();

        //  Предвычисленный словарь темы (Set для O(1) contains)
        Set<String> topicWords = tokenizeOptimized(topic);

        // Шаг 2: Оценка — один проход, без вложенных циклов
        List<NewsArticle> scored = new ArrayList<>(articles.size() / 20); // ~2500
        for (NewsArticle article : articles) {
            double score = computeOptimizedScore(topicWords, article);
            if (score > 0.001) {
                //  Избегаем копирования — setScore напрямую
                article.setScore(score);
                article.setScoredAt(LocalDateTime.now());
                scored.add(article);
            }
        }

        //  Top-10 без O(n log n) сортировки
        List<NewsArticle> top10 = getTopK(scored, 10);

        double topScore = top10.isEmpty() ? 0.0 : top10.get(0).getScore();
        double avgScore = scored.stream().mapToDouble(NewsArticle::getScore).average().orElse(0.0);

        long duration = System.currentTimeMillis() - startTime;
        log.info("✅ Optimized scoring: {} → {} relevant in {} ms (×{:.1f} faster)", 
                articles.size(), scored.size(), duration, 3000.0 / duration);

        return Mono.just(new ScoringResponse(
                topic, scored.size(), top10, avgScore, topScore, duration
        ));
    }

    // Tokenizer без regex-компиляции и split-аллокаций
    private Set<String> tokenizeOptimized(String text) {
        if (text == null || text.trim().isEmpty()) return Collections.emptySet();

        String cleaned = NON_ALPHANUM.matcher(text.toLowerCase()).replaceAll(" ");
        cleaned = MULTIPLE_SPACES.matcher(cleaned).replaceAll(" ").trim();

        Set<String> tokens = new HashSet<>();
        int start = 0;
        for (int i = 0; i <= cleaned.length(); i++) {
            if (i == cleaned.length() || cleaned.charAt(i) == ' ') {
                if (i > start) {
                    String word = cleaned.substring(start, i);
                    if (word.length() >= 2) {
                        tokens.add(word);
                    }
                }
                start = i + 1;
            }
        }
        return tokens;
    }

    //  Однопроходный scoring без повторной токенизации
    private double computeOptimizedScore(Set<String> topicWords, NewsArticle article) {
        // Токенизация единожды
        Set<String> titleWords = tokenizeOptimized(article.getTitle());
        Set<String> contentWords = tokenizeOptimized(article.getContent());

        int titleMatches = 0;
        int contentMatches = 0;

        // O(|title| + |content|), а не O(|topic| × (|title| + |content|))
        for (String tw : titleWords) {
            if (topicWords.contains(tw)) titleMatches++;
        }
        for (String cw : contentWords) {
            if (topicWords.contains(cw)) contentMatches++;
        }

        double rawScore = titleMatches * 3.0 + contentMatches * 1.0;
        if (rawScore == 0) return 0.0;

        // Длина и уникальность — без повторной токенизации
        int titleSize = titleWords.size();
        int contentSize = contentWords.size();
        int totalTokens = titleSize + contentSize;
        if (totalTokens == 0) return rawScore;

        double lengthPenalty = Math.log1p(totalTokens);
        double diversityBonus = (double) (titleSize + contentSize) / totalTokens; // = 1.0, но оставим для семантики

        return rawScore * diversityBonus / (1.0 + 0.05 * lengthPenalty);
    }

    // Top-K через PriorityQueue (O(n log k))
    private List<NewsArticle> getTopK(List<NewsArticle> list, int k) {
        if (list.isEmpty() || k <= 0) return Collections.emptyList();
        if (list.size() <= k) {
            list.sort((a, b) -> Double.compare(b.getScore(), a.getScore()));
            return list;
        }

        PriorityQueue<NewsArticle> pq = new PriorityQueue<>(k + 1, 
            Comparator.comparingDouble(NewsArticle::getScore));
        for (NewsArticle a : list) {
            pq.offer(a);
            if (pq.size() > k) pq.poll();
        }

        List<NewsArticle> result = new ArrayList<>(pq);
        result.sort((a, b) -> Double.compare(b.getScore(), a.getScore()));
        return result;
    }

    //  Быстрая генерация без UUID и избыточных аллокаций
    private List<NewsArticle> generateFakeArticles(int count) {
        Random rnd = ThreadLocalRandom.current();
        String[] categories = {"music", "technology", "sports", "science", "business", "politics", "arts"};
        List<NewsArticle> list = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            String placeholder = "topic" + (i % 20);
            String title = String.format(TEMPLATES.get(i % TEMPLATES.size()), placeholder);

            StringBuilder content = new StringBuilder();
            int fragCount = 3 + rnd.nextInt(3);
            for (int j = 0; j < fragCount; j++) {
                content.append(CONTENT_FRAGMENTS.get(rnd.nextInt(CONTENT_FRAGMENTS.size())));
                if (j < fragCount - 1) content.append(' ');
            }

            NewsArticle article = new NewsArticle();
            article.setId("news-" + Long.toHexString(rnd.nextLong())); // быстрее UUID
            article.setTitle(title);
            article.setContent(content.toString());
            article.setCategory(categories[i % categories.length]);
            article.setPublishedAt(LocalDateTime.now().minusDays(rnd.nextInt(90)));
            article.setAuthor("Reporter " + (i % 25 + 1));
            article.setScore(0.0);
            article.setScoredAt(null);
            list.add(article);
        }
        return list;
    }
}