package com.nexachat.config;

import static org.assertj.core.api.Assertions.assertThat;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;
/**
 * A Spring bean that declares more than one constructor is only instantiable
 * when exactly one of them is marked {@code @Autowired}; otherwise the container
 * falls back to a no-arg constructor and the whole application fails to start.
 * Unit tests that call a constructor directly never see this, so the wiring is
 * asserted over every scanned component instead.
 */
public class ComponentConstructorWiringTest {

    @Test
    @DisplayName("every multi-constructor component marks exactly one public @Autowired constructor")
    public void multiConstructorComponentsDeclareOneAutowiredConstructor() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        Set<BeanDefinition> candidates = scanner.findCandidateComponents("com.nexachat");

        assertThat(candidates).as("component scan must find the application beans").isNotEmpty();

        List<String> violations = new ArrayList<>();
        int multiConstructorBeans = 0;
        for (BeanDefinition definition : candidates) {
            String className = definition.getBeanClassName();
            if (className == null) {
                continue;
            }
            Class<?> type = Class.forName(className);
            if (type.isAnnotation() || type.isInterface() || Modifier.isAbstract(type.getModifiers())) {
                continue;
            }
            Constructor<?>[] constructors = type.getDeclaredConstructors();
            if (constructors.length <= 1) {
                continue;
            }
            multiConstructorBeans++;
            long marked = 0;
            for (Constructor<?> constructor : constructors) {
                if (constructor.isAnnotationPresent(Autowired.class)
                        && Modifier.isPublic(constructor.getModifiers())) {
                    marked++;
                }
            }
            if (marked != 1) {
                violations.add(className + " declares " + constructors.length
                        + " constructors but " + marked + " public @Autowired ones");
            }
        }

        assertThat(multiConstructorBeans)
                .as("the scan must reach the known multi-constructor beans")
                .isGreaterThan(0);
        assertThat(violations)
                .as("Spring cannot instantiate these beans; the application context would fail to start")
                .isEmpty();
    }
}
