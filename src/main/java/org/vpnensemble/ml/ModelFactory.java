package org.vpnensemble.ml;

import java.util.ArrayList;
import java.util.List;
import weka.classifiers.Classifier;
import weka.classifiers.bayes.NaiveBayes;
import weka.classifiers.functions.Logistic;
import weka.classifiers.functions.SMO;
import weka.classifiers.meta.FilteredClassifier;
import weka.classifiers.meta.Vote;
import weka.classifiers.trees.J48;
import weka.classifiers.trees.RandomForest;
import weka.core.SelectedTag;
import weka.filters.Filter;
import weka.filters.MultiFilter;
import weka.filters.supervised.instance.ClassBalancer;
import weka.filters.unsupervised.attribute.Normalize;
import weka.filters.unsupervised.attribute.PrincipalComponents;

/** Weka configurations. Everything not set here is the Weka 3.9.6 default. */
public final class ModelFactory {
    public static final String[] ALL =
            {"SVM", "RF", "NB", "LR", "DT", "RF+SVM+LR", "RF+SVM+DT", "RF+SVM+NB"};

    /** Weka's default has no limit and may never stop on separable classes. */
    public static final int LOGISTIC_ITERATIONS = 200;

    private final int components;
    private final boolean majority;

    /**
     * @param components number of principal components; 0 keeps the original features
     * @param majority   true: majority vote; false: average of class probabilities
     */
    public ModelFactory(int components, boolean majority) {
        this.components = components;
        this.majority = majority;
    }

    /**
     * PCA, min-max scaling and class weights live inside the classifier, so whatever data trains
     * the model is the only data that fits them. In cross-validation this makes them fold-local.
     */
    public Classifier create(String name, boolean balanced, int seed) throws Exception {
        PrincipalComponents pca = new PrincipalComponents();
        pca.setVarianceCovered(1.0);
        pca.setMaximumAttributes(Math.max(1, components));
        MultiFilter prepare = new MultiFilter();
        prepare.setFilters(components == 0 ? new Filter[] {new Normalize()}
                : new Filter[] {pca, new Normalize()});

        Classifier model = learner(name, seed);
        if (balanced) {
            FilteredClassifier weighted = new FilteredClassifier();
            weighted.setFilter(new ClassBalancer());
            weighted.setClassifier(model);
            model = weighted;
        }
        FilteredClassifier pipeline = new FilteredClassifier();
        pipeline.setFilter(prepare);
        pipeline.setClassifier(model);
        return pipeline;
    }

    private Classifier learner(String name, int seed) {
        if (name.contains("+")) {
            List<Classifier> members = new ArrayList<>();
            for (String part : name.split("\\+")) members.add(learner(part, seed));
            Vote vote = new Vote();
            vote.setClassifiers(members.toArray(new Classifier[0]));
            vote.setCombinationRule(new SelectedTag(
                    majority ? Vote.MAJORITY_VOTING_RULE : Vote.AVERAGE_RULE, Vote.TAGS_RULES));
            vote.setSeed(seed);
            return vote;
        }
        switch (name) {
            case "RF":
                RandomForest rf = new RandomForest();
                rf.setSeed(seed);
                return rf;
            case "SVM": return new SMO();
            case "NB": return new NaiveBayes();
            case "LR":
                Logistic lr = new Logistic();
                lr.setMaxIts(LOGISTIC_ITERATIONS);
                return lr;
            case "DT": return new J48();
            default: throw new IllegalArgumentException("unknown model " + name);
        }
    }
}
