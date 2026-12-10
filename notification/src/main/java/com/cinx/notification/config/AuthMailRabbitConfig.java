package com.cinx.notification.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** Topology of the verification and reset code mails: its own exchange keeps the code off `auth.#`. */
@Configuration
public class AuthMailRabbitConfig {

    @Bean
    public TopicExchange authMailExchange() {
        return ExchangeBuilder.topicExchange("auth.mail.exchange").durable(true).build();
    }

    @Bean
    public Queue authMailQueue() {
        return QueueBuilder.durable("notification.auth-mail.queue")
                .withArgument("x-dead-letter-exchange", "dlx.exchange")
                .withArgument("x-dead-letter-routing-key", "auth-mail.dead")
                .build();
    }

    @Bean
    public Binding authMailCodeRequestedBinding() {
        return BindingBuilder.bind(authMailQueue()).to(authMailExchange()).with("auth.mail.code-requested");
    }

    @Bean
    public Queue authMailDeadLetterQueue() {
        // a dead code is useless after its 10 minutes; do not keep it around
        return QueueBuilder.durable("notification.auth-mail.dead.queue").ttl(15 * 60 * 1000).build();
    }

    @Bean
    public Binding authMailDeadLetterBinding(@Qualifier("deadLetterExchange") DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(authMailDeadLetterQueue()).to(deadLetterExchange).with("auth-mail.dead");
    }

    @Bean
    @ConditionalOnMissingBean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
